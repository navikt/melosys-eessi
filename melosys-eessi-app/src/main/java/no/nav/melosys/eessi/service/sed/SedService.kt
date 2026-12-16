package no.nav.melosys.eessi.service.sed

import mu.KotlinLogging
import no.nav.melosys.eessi.controller.dto.BucOgSedOpprettetDto
import no.nav.melosys.eessi.controller.dto.SedDataDto
import no.nav.melosys.eessi.integration.eux.rina_api.dto.SedJournalstatus
import no.nav.melosys.eessi.controller.dto.SedStatus
import no.nav.melosys.eessi.models.BucType
import no.nav.melosys.eessi.models.FagsakRinasakKobling
import no.nav.melosys.eessi.models.SedType
import no.nav.melosys.eessi.models.SedVedlegg
import no.nav.melosys.eessi.models.buc.BUC
import no.nav.melosys.eessi.models.buc.SedVersjonSjekker.verifiserSedVersjonErBucVersjon
import no.nav.melosys.eessi.models.exception.IntegrationException
import no.nav.melosys.eessi.models.exception.MappingException
import no.nav.melosys.eessi.models.exception.NotFoundException
import no.nav.melosys.eessi.models.exception.PreconditionFailedException
import no.nav.melosys.eessi.models.exception.ValidationException
import no.nav.melosys.eessi.models.sed.SED
import no.nav.melosys.eessi.service.eux.EuxService
import no.nav.melosys.eessi.service.eux.OpprettBucOgSedResponse
import no.nav.melosys.eessi.service.saksrelasjon.SaksrelasjonService
import no.nav.melosys.eessi.service.sed.mapper.SedMapperFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.util.*
import java.util.concurrent.TimeUnit
import no.nav.melosys.eessi.controller.dto.OpprettBucOgSedDtoV2
import no.nav.melosys.eessi.integration.saf.SafConsumer

private val log = KotlinLogging.logger {}

@Service
class SedService(
    private val euxService: EuxService,
    private val saksrelasjonService: SaksrelasjonService,
    @Value("\${rina.pause-foer-sending-av-sed:10}") private val pauseFørSendingAvSed: Long,
    private val jsonFieldMasker: JsonFieldMasker,
    private val safConsumer: SafConsumer,
    private val sedMapperFactory: SedMapperFactory
) {

    fun opprettBucOgSed(
        opprettBucOgSedDtoV2: OpprettBucOgSedDtoV2
    ): BucOgSedOpprettetDto {
        val gsakSaksnummer = opprettBucOgSedDtoV2.sedDataDto.gsakSaksnummer
            ?: throw MappingException("GsakId er påkrevd!")
        log.info("Oppretter buc og sed, gsakSaksnummer: {}", gsakSaksnummer)
        val mottakere = opprettBucOgSedDtoV2.sedDataDto.mottakerIder
        val sedType = opprettBucOgSedDtoV2.bucType.hentFørsteLovligeSed()
        val sed = sedMapperFactory.mapTilSed(sedType, opprettBucOgSedDtoV2.sedDataDto)
        validerMottakerInstitusjoner(opprettBucOgSedDtoV2.bucType, mottakere!!)
        val response = opprettEllerOppdaterBucOgSed(opprettBucOgSedDtoV2, sed, gsakSaksnummer, mottakere)
        if (opprettBucOgSedDtoV2.sedDataDto.bruker.harSensitiveOpplysninger) {
            euxService.settSakSensitiv(response.rinaSaksnummer!!)
        }
        if (sedType.name.startsWith("H")) {
            euxService.settSedJournalstatus(
                response.rinaSaksnummer!!,
                tilUUIDMedBindestreker(response.dokumentId!!),
                0,
                SedJournalstatus.MELOSYS_JOURNALFOERER
            )
        }
        if (opprettBucOgSedDtoV2.sendAutomatisk) {
            executeWithSedLogging("Feil ved sendSed", opprettBucOgSedDtoV2.sedDataDto, sed) {
                sendSed(response.rinaSaksnummer!!, response.dokumentId!!, sed.sedType!!)
            }
        }
        return BucOgSedOpprettetDto(
            rinaSaksnummer = response.rinaSaksnummer,
            rinaUrl = euxService.hentRinaUrl(response.rinaSaksnummer)
        )
    }

    private fun tilUUIDMedBindestreker(uuidString: String): String = UUID.fromString(
        uuidString.substring(0, 8) + "-" +
            uuidString.substring(8, 12) + "-" +
            uuidString.substring(12, 16) + "-" +
            uuidString.substring(16, 20) + "-" +
            uuidString.substring(20)
    ).toString()

    private fun validerMottakerInstitusjoner(bucType: BucType, mottakere: Collection<String>) {
        if (mottakere.isEmpty()) {
            throw ValidationException("Mottakere er påkrevd")
        } else if (!bucType.erMultilateralLovvalgBuc() && mottakere.size > 1) {
            throw ValidationException("$bucType kan ikke ha flere mottakere!")
        }
    }

    /*
     NB! Må legge inn en sleep grunnet problematikk i RINA.
     Ved opprettelse av SED og umiddelbar sending rett etter, *kan* Rina-saken bli "skadd" ved opprettelse.
     Det kan videre føre til at vi ikke kan se svar-SEDer vi mottar fra utlandet, som vil påvirke tiden det tar før vi får ut vedtak til bruker
      */
    private fun pauseGrunnetProblematikkiRINA() {
        TimeUnit.SECONDS.sleep(pauseFørSendingAvSed)
    }

    private fun sendSed(rinaSaksnummer: String, dokumentId: String, sedType: String) {
        try {
            pauseGrunnetProblematikkiRINA()
            euxService.sendSed(rinaSaksnummer, dokumentId, sedType)
        } catch (e: IntegrationException) {
            log.error("Feil ved oppretting og/eller sending av buc og sed. Exception fanges for å slette saksrelasjon.")
            slettBucOgSaksrelasjon(rinaSaksnummer)
            throw e
        } catch (e: InterruptedException) {
            log.error("Uventet InterruptedException", e)
            Thread.currentThread().interrupt()
            slettBucOgSaksrelasjon(rinaSaksnummer)
            throw RuntimeException(e)
        }
    }

    private fun slettBucOgSaksrelasjon(rinaSaksnummer: String) {
        try {
            euxService.slettBUC(rinaSaksnummer)
        } catch (e: NotFoundException) {
            log.warn("BUC {} finnes ikke, ignorerer feil ved sletting", rinaSaksnummer)
        } catch (e: PreconditionFailedException) {
            log.warn("BUC {} kunne ikke slettes (PRECONDITION_FAILED), ignorerer", rinaSaksnummer)
        }
        saksrelasjonService.slettVedRinaId(rinaSaksnummer)
    }

    fun genererPdfFraSed(sedDataDto: SedDataDto, sedType: SedType): ByteArray? {
        val sed = sedMapperFactory.mapTilSed(sedType, sedDataDto)
        return executeWithSedLogging("Feil ved genererPdfFraSed", sedDataDto, sed) {
            euxService.genererPdfFraSed(sed)
        }
    }

    fun sendPåEksisterendeBuc(sedDataDto: SedDataDto, rinaSaksnummer: String, sedType: SedType) {
        val buc = euxService.hentBuc(rinaSaksnummer)
        val sed = sedMapperFactory.mapTilSed(sedType, sedDataDto)
        verifiserSedVersjonErBucVersjon(buc, sed)

        if (håndterEksisterendeSed(buc, rinaSaksnummer, sedType, sedDataDto, sed)) return

        return executeWithSedLogging("Feil ved sendPåEksisterendeBuc", sedDataDto, sed) {
            euxService.opprettOgSendSed(sed, rinaSaksnummer)
        }
    }

    /**
     * Sjekker om det allerede finnes en utgående SED av riktig type i BUCen.
     * Returnerer true hvis situasjonen er håndtert (SED allerede sendt, eller utkast sendt),
     * false hvis vi skal fortsette med å opprette ny SED.
     */
    private fun håndterEksisterendeSed(
        buc: BUC, rinaSaksnummer: String, sedType: SedType, sedDataDto: SedDataDto, sed: SED
    ): Boolean {
        val eksisterendeSed = buc.finnUtgåendeDokumentVedSedType(sedType.name) ?: return false
        val status = SedStatus.fraEngelskStatus(eksisterendeSed.status)

        when (status) {
            SedStatus.SENDT -> {
                log.info(
                    "SED {} av type {} er allerede sendt i rinasak {}. Hopper over opprettelse og sending.",
                    eksisterendeSed.id, sedType, rinaSaksnummer
                )
                return true
            }
            SedStatus.UTKAST -> {
                log.info(
                    "SED {} av type {} finnes som utkast i rinasak {}. Sender eksisterende utkast.",
                    eksisterendeSed.id, sedType, rinaSaksnummer
                )
                executeWithSedLogging("Feil ved sending av eksisterende utkast", sedDataDto, sed) {
                    euxService.sendSed(rinaSaksnummer, eksisterendeSed.id, sedType.name)
                }
                return true
            }
            else -> {
                log.info(
                    "SED {} av type {} finnes med status {} i rinasak {}. Oppretter og sender ny.",
                    eksisterendeSed.id, sedType, status, rinaSaksnummer
                )
                return false
            }
        }
    }

    private fun opprettEllerOppdaterBucOgSed(
        request: OpprettBucOgSedDtoV2,
        sed: SED,
        gsakSaksnummer: Long,
        mottakerIder: List<String>
    ): OpprettBucOgSedResponse {
        val feilmelding = "opprettEllerOppdaterBucOgSed feilet"
        if (request.oppdaterEksisterende && request.bucType.meddelerLovvalg()) {
            val oppdatert = executeWithSedLogging(feilmelding, request.sedDataDto, sed) {
                oppdaterSedHvisMulig(sed, gsakSaksnummer, request.bucType)
            }
            if (oppdatert != null) return oppdatert
        }

        val vedlegg = request.vedlegg.map {
            SedVedlegg(it.tittel, safConsumer.hentDokument(it.journalpostId, it.dokumentId))
        }
        return executeWithSedLogging(feilmelding, request.sedDataDto, sed) {
            opprettOgLagreSaksrelasjon(sed, vedlegg, request.bucType, gsakSaksnummer, mottakerIder)
        }
    }

    private fun oppdaterSedHvisMulig(sed: SED, gsakSaksnummer: Long, bucType: BucType): OpprettBucOgSedResponse? {
        val koblinger = saksrelasjonService.finnVedGsakSaksnummerOgBucType(gsakSaksnummer, bucType)
        val buc = finnAapenEksisterendeSak(koblinger) ?: return null
        val dokument = buc.finnDokumentVedSedType(sed.sedType!!) ?: return null
        val dokumentId = dokument.id!!
        if (!buc.sedKanOppdateres(dokumentId)) return null

        verifiserSedVersjonErBucVersjon(buc, sed)
        log.info("SED {} på rinasak {} oppdateres", dokumentId, buc.id)
        euxService.oppdaterSed(buc.id, dokumentId, sed)
        return OpprettBucOgSedResponse(buc.id, dokumentId)
    }

    private fun finnAapenEksisterendeSak(eksisterendeSaker: List<FagsakRinasakKobling>): BUC? =
        eksisterendeSaker.firstNotNullOfOrNull { kobling ->
            euxService.finnBUC(kobling.rinaSaksnummer).orElse(null)?.takeIf { it.erÅpen() }
        }

    private fun opprettOgLagreSaksrelasjon(
        sed: SED,
        vedlegg: Collection<SedVedlegg>,
        bucType: BucType,
        gsakSaksnummer: Long,
        mottakerIder: List<String>
    ): OpprettBucOgSedResponse {
        val opprettBucOgSedResponse = euxService.opprettBucOgSed(bucType, mottakerIder, sed, vedlegg)
        saksrelasjonService.lagreKobling(gsakSaksnummer, opprettBucOgSedResponse.rinaSaksnummer, bucType)
        log.info("gsakSaksnummer {} lagret med rinaId {}", gsakSaksnummer, opprettBucOgSedResponse.rinaSaksnummer)
        return opprettBucOgSedResponse
    }

    private fun <T> executeWithSedLogging(description: String, sedDataDto: SedDataDto, sed: SED, action: () -> T): T =
        try {
            action()
        } catch (e: Exception) {
            log.error {
                "$description: ${e.message}\n" +
                    "SedDataDto:\n${jsonFieldMasker.toMaskedJson(sedDataDto)}\n" +
                    "SED:\n${jsonFieldMasker.toMaskedJson(sed)}"
            }
            throw e
        }
}
