package no.nav.melosys.eessi.service.innsyn

import tools.jackson.databind.JsonNode
import java.time.LocalDateTime
import java.time.OffsetDateTime

data class InnsynForPerson(
    val omUttrekket: OmUttrekket,
    val rinasaker: List<InnsynRinasak>
) {
    // Spring logger svaret med toString på debug-nivå
    override fun toString() = "InnsynForPerson(${rinasaker.size} RINA-saker)"
}

data class OmUttrekket(
    val tidspunkt: OffsetDateTime,
    val kilder: List<String>,
    val begrensninger: List<String>,
    val andrePersoner: List<AnnenPerson>
)

data class AnnenPerson(val ident: String, val forekomster: List<Forekomst>)

data class Forekomst(val rinaSaksnummer: String, val felt: Identfelt)

enum class Identfelt { IDENTIFISERING, NAV_BRUKER, GAMMEL_IDENTIFISERING }

data class InnsynRinasak(
    val rinaSaksnummer: String,
    val bucType: String?,
    val arkivsaksnummer: Long?,
    val funnetVia: List<Søk>,
    val identifisering: Identifiseringsstatus,
    val identifisertIdent: String?,
    val identifiseringsoppgaver: List<String>,
    val mottatteSeder: List<MottattSed>,
    val sendteSeder: List<SendtSed>,
    val mottatteSederFraGammelTabell: List<GammelMottattSed>,
    val journalposter: List<JournalpostForSed>,
    val lagredeSeder: List<LagretSed>
)

enum class Søk { ARKIVSAKSNUMMER, IDENTIFISERING, SED_HENDELSE }

enum class Identifiseringsstatus { IDENTIFISERT_TIL_PERSONEN, IDENTIFISERT_TIL_ANNEN_PERSON, IKKE_IDENTIFISERT }

data class MottattSed(
    val sedType: String?,
    val sedId: String?,
    val rinaDokumentId: String?,
    val sedVersjon: String?,
    val avsenderId: String?,
    val avsenderNavn: String?,
    val mottakerId: String?,
    val mottakerNavn: String?,
    val navBruker: String?,
    val journalpostId: String?,
    val mottatt: LocalDateTime?
)

data class SendtSed(
    val sedType: String?,
    val sedId: String?,
    val rinaDokumentId: String?,
    val sedVersjon: String?,
    val avsenderId: String?,
    val avsenderNavn: String?,
    val mottakerId: String?,
    val mottakerNavn: String?,
    val navBruker: String?,
    val journalpostId: String?
)

data class GammelMottattSed(
    val sedType: String?,
    val sedId: String?,
    val rinaDokumentId: String?,
    val sedVersjon: String?,
    val avsenderId: String?,
    val avsenderNavn: String?,
    val mottakerId: String?,
    val mottakerNavn: String?,
    val navBruker: String?,
    val identifisertIdent: String?,
    val arkivsaksnummer: String?,
    val journalpostId: String?,
    val dokumentId: String?,
    val identifiseringsoppgaveId: String?,
    val mottatt: LocalDateTime?
)

data class JournalpostForSed(
    val journalpostId: String,
    val sedType: String,
    val sedId: String,
    val sedVersjon: String
)

data class LagretSed(
    val sedId: String,
    val lagringsårsak: String,
    val lagret: OffsetDateTime?,
    val sed: JsonNode
)
