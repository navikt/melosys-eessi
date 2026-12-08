package no.nav.melosys.eessi.controller

import io.swagger.v3.oas.annotations.Operation
import mu.KotlinLogging
import no.nav.melosys.eessi.controller.dto.InnsynForespørselDto
import no.nav.melosys.eessi.controller.interceptor.AdminTilgangInterceptor
import no.nav.melosys.eessi.service.innsyn.InnsynForPerson
import no.nav.melosys.eessi.service.innsyn.InnsynService
import no.nav.security.token.support.core.api.Protected
import no.nav.security.token.support.core.context.TokenValidationContextHolder
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

private val log = KotlinLogging.logger { }

@Protected
@RestController
@RequestMapping("/admin/innsyn")
class InnsynAdminTjeneste(
    private val innsynService: InnsynService,
    private val tokenValidationContextHolder: TokenValidationContextHolder
) {

    @Operation(
        operationId = OPERATION_ID,
        summary = "Innsynsuttrekk for én person",
        description = """
            Returnerer RINA-sakene, SED-hendelsene og identifiseringen melosys-eessi har lagret om personen,
            til et innsynskrav fra NKS. Identene og arkivsaksnumrene kommer fra melosys-api sitt uttrekk og
            sendes bare i body. Krever personkall fra driftsgruppen; maskintoken avvises.
        """
    )
    @PostMapping("/person", consumes = [MediaType.APPLICATION_JSON_VALUE], produces = [MediaType.APPLICATION_JSON_VALUE])
    fun hentInnsynForPerson(@RequestBody forespørsel: InnsynForespørselDto): ResponseEntity<InnsynForPerson> {
        if (erMaskinkall()) throw InnsynAvvist(HttpStatus.FORBIDDEN, MASKINKALL_AVVIST)

        val identer = forespørsel.identer.map { ident ->
            ident?.takeIf { IDENT.matches(it) } ?: throw InnsynAvvist(HttpStatus.BAD_REQUEST, UGYLDIGE_IDENTER)
        }.toSet()
        if (identer.isEmpty()) throw InnsynAvvist(HttpStatus.BAD_REQUEST, UGYLDIGE_IDENTER)

        val arkivsaksnumre = forespørsel.arkivsaksnumre.map { arkivsaksnummer ->
            arkivsaksnummer?.takeIf { SIFRE.matches(it) }?.toLongOrNull() ?: throw InnsynAvvist(HttpStatus.BAD_REQUEST, UGYLDIGE_ARKIVSAKSNUMRE)
        }.toSet()

        return ResponseEntity.ok(innsynService.hentInnsynForPerson(identer, arkivsaksnumre))
    }

    // Går foran RestExceptionHandler, som logger og returnerer e.message. Meldingen kan ha identer fra body,
    // også når body ikke kan leses (Jackson tar med verdien i feilmeldingen).
    @ExceptionHandler(Exception::class)
    fun håndterFeil(e: Exception): ResponseEntity<Map<String, String>> = when (e) {
        is InnsynAvvist -> {
            log.warn { "Innsynsuttrekk avvist: ${e.melding}" }
            svar(e.status, e.melding)
        }

        is HttpMessageNotReadableException -> {
            log.warn { "Innsynsuttrekk avvist: body kunne ikke leses (${unntakskjede(e)})" }
            svar(HttpStatus.BAD_REQUEST, UGYLDIG_BODY)
        }

        else -> {
            log.error { "Innsynsuttrekk feilet: ${unntakskjede(e)}" }
            svar(HttpStatus.INTERNAL_SERVER_ERROR, TEKNISK_FEIL)
        }
    }

    private fun svar(status: HttpStatus, melding: String) =
        ResponseEntity.status(status)
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("error" to status.reasonPhrase, "message" to melding))

    private fun unntakskjede(e: Throwable) = generateSequence(e) { it.cause }.joinToString(" <- ") { it.javaClass.name }

    private fun erMaskinkall() =
        tokenValidationContextHolder.getTokenValidationContext()
            .getJwtToken(AdminTilgangInterceptor.ISSUER)
            ?.jwtTokenClaims
            ?.getStringClaim("idtyp") == AdminTilgangInterceptor.IDTYP_MASKIN

    private class InnsynAvvist(val status: HttpStatus, val melding: String) : RuntimeException(melding)

    companion object {
        // melosys-console skjuler operasjonen og holder svaret utenfor historikken ved eksakt navn
        const val OPERATION_ID = "hentInnsynForPerson"

        const val MASKINKALL_AVVIST = "Innsynsuttrekk krever personkall, ikke maskintoken"
        const val UGYLDIGE_IDENTER = "identer må ha minst én ident, og hver ident må være 11 sifre"
        const val UGYLDIGE_ARKIVSAKSNUMRE = "arkivsaksnumre må være tall"
        const val UGYLDIG_BODY = "Body kunne ikke leses"
        const val TEKNISK_FEIL = "Innsynsuttrekket feilet. Se loggen for unntakstype."

        private val IDENT = Regex("^\\d{11}$")
        private val SIFRE = Regex("^\\d+$")
    }
}
