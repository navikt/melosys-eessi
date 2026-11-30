package no.nav.melosys.eessi.models.buc

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import mu.KotlinLogging
import no.nav.melosys.eessi.controller.dto.SedStatus
import no.nav.melosys.eessi.models.BucType
import no.nav.melosys.eessi.models.SedType
import java.time.ZonedDateTime
import java.util.*

private val log = KotlinLogging.logger {}

@JsonIgnoreProperties(ignoreUnknown = true)
data class BUC(
    val id: String? = null,
    val startDate: ZonedDateTime? = null,
    val lastUpdate: ZonedDateTime? = null,
    val status: String? = null,
    val creator: Creator? = null, // TODO: gjør denne none-nullable
    @JsonSetter(nulls = Nulls.AS_EMPTY)
    val documents: List<Document> = listOf(),
    @JsonSetter(nulls = Nulls.AS_EMPTY)
    val actions: List<Action> = listOf(),
    @JsonProperty("processDefinitionName") val bucType: String? = null, // TODO: gjør denne none-nullable
    @JsonProperty("processDefinitionVersion") val bucVersjon: String? = null, // TODO: gjør denne none-nullable
    @JsonSetter(nulls = Nulls.AS_EMPTY)
    val participants: Collection<Participant> = listOf(),
    val internationalId: String? = null
) {
    fun hentAvsenderLand(): String = creator!!.organisation!!.countryCode!!

    fun kanOppretteEllerOppdatereSed(sedType: SedType): Boolean = actions.any {
        it.documentType.equals(sedType.name, ignoreCase = true) &&
            it.operation?.uppercase() in setOf("UPDATE", "CREATE")
    }

    fun hentDokument(dokumentID: String): Document =
        documents.firstOrNull { it.id.equals(dokumentID, ignoreCase = true) }
            ?: throw NoSuchElementException("No document found with ID: $dokumentID")

    fun hentSistOppdaterteDocument(): Document? {
        return documents.filter { SedStatus.erGyldigEngelskStatus(it.status) }.maxWithOrNull(compareBy { it.lastUpdate })
    }

    fun erÅpen(): Boolean = !"closed".equals(status, ignoreCase = true)

    fun finnDokumentVedSedType(sedType: String): Document? =
        finnDokumenterVedSedType(sedType).minWithOrNull(Comparator.comparing { document: Document ->
            SedStatus.fraEngelskStatus(document.status) ?: SedStatus.TOM
        })

    fun finnUtgåendeDokumentVedSedType(sedType: String): Document? =
        documents.filter { it.type == sedType && !it.erInngående() && it.erOpprettet() }
            .sortedBy { SedStatus.fraEngelskStatus(it.status)?.ordinal ?: Int.MAX_VALUE }
            .firstOrNull()

    fun sedKanOppdateres(id: String): Boolean = actions.filter { id == it.documentId }
        .any { "Update".equals(it.operation, ignoreCase = true) }

    fun kanLukkesAutomatisk(): Boolean = when (BucType.valueOf(bucType!!)) {
        BucType.LA_BUC_06 ->
            harMottattSedTypeAntallDagerSiden(SedType.A006, 30) && kanOppretteEllerOppdatereSed(SedType.X001)

        BucType.LA_BUC_01 -> {
            val harMottattA002EllerA011 = harMottattSedTypeAntallDagerSiden(SedType.A002, 60) ||
                harMottattSedTypeAntallDagerSiden(SedType.A011, 60)

            harMottattA002EllerA011 && kanOppretteEllerOppdatereSed(SedType.X001) && sisteMottattLovvalgSED()
        }

        BucType.LA_BUC_03 -> {
            val harMotattX012 = harIkkeDokumentVedTypeOgStatus(SedType.X012, SedStatus.MOTTATT) || harMottattSedTypeAntallDagerSiden(SedType.X012, 30)
            val harSentX013 = harIkkeDokumentVedTypeOgStatus(SedType.X013, SedStatus.SENDT) || harSendtSedTypeAntallDagerSiden(SedType.X013, 30)
            val harSentA008 = harSendtSedTypeAntallDagerSiden(SedType.A008, 30)

            harMotattX012 && harSentX013 && harSentA008 && kanOppretteEllerOppdatereSed(SedType.X001)
        }

        BucType.LA_BUC_02 -> kanLukkeLaBuc02()

        else -> kanOppretteEllerOppdatereSed(SedType.X001)
    }

    fun finnFørstMottatteSed(): Optional<Document> {
        return documents
            .filter { it.erInngående() }
            .filter { it.erOpprettet() }
            .filter { it.erIkkeX100() }
            .minByOrNull { it.creationDate!! }
            .let { Optional.ofNullable(it) } // Fjern Optional når vi kan har konvertert IdentifiseringKontrollService til Kotlin
    }

    fun hentMottakere(): Set<String> = participants
        .filter { it.erMotpart() }
        .map { it.organisation!!.id!! }
        .toSet()

    private fun kanLukkeLaBuc02(): Boolean {
        val sendtA003 = documents
            .filter { it.type == SedType.A003.name }
            .firstOrNull { SedStatus.SENDT.engelskStatus.equals(it.status, ignoreCase = true) }
        val a003Dato = sendtA003?.lastUpdate
        if (sendtA003 != null && a003Dato == null) {
            log.warn("Lukker ikke BUC {}: sendt A003 mangler lastUpdate", id)
            return false
        }
        if (a003Dato == null || !sendtA003.erAntallDagerSidenOppdatering(60)) return false

        val mottatte = documents.filter { it.erInngående() && it.erOpprettet() && it.erIkkeX100() }
        if (mottatte.any { it.lastUpdate == null }) {
            log.warn("Lukker ikke BUC {}: mottatt SED mangler lastUpdate", id)
            return false
        }

        val mottatteEtterA003 = mottatte.filter { it.lastUpdate!!.isAfter(a003Dato) }

        val bareTillatteMottatt = mottatteEtterA003.all { dok -> TILLATTE_MOTTATTE_LA_BUC_02.any { it.name == dok.type } }
        val sisteMottatteErA012 = mottatteEtterA003.maxByOrNull { it.lastUpdate!! }?.type == SedType.A012.name

        return (bareTillatteMottatt || sisteMottatteErA012) && kanOppretteEllerOppdatereSed(SedType.X001)
    }

    private fun sisteMottattLovvalgSED(): Boolean = documents
        .filter { it.erInngående() }
        .filter { it.erOpprettet() }
        .filter { it.erLovvalgSED() }
        .maxByOrNull { it.lastUpdate!! }?.erAntallDagerSidenOppdatering(60) ?: false


    private fun finnDokumenterVedSedType(sedType: String): List<Document> = documents.filter { d: Document -> sedType == d.type }

    private fun finnDokumentVedTypeOgStatus(sedType: SedType, status: SedStatus): Document? =
        finnDokumenterVedSedType(sedType.name).firstOrNull { d: Document -> status.engelskStatus == d.status }

    private fun harIkkeDokumentVedTypeOgStatus(sedType: SedType, status: SedStatus): Boolean =
        finnDokumentVedTypeOgStatus(sedType, status) == null

    private fun harMottattSedTypeAntallDagerSiden(sedType: SedType, minstAntallDagerSidenMottatt: Long): Boolean =
        finnDokumentVedTypeOgStatus(sedType, SedStatus.MOTTATT)?.erAntallDagerSidenOppdatering(minstAntallDagerSidenMottatt) ?: false

    private fun harSendtSedTypeAntallDagerSiden(sedType: SedType, minstAntallDagerSidenMottatt: Long): Boolean =
        finnDokumentVedTypeOgStatus(sedType, SedStatus.SENDT)?.erAntallDagerSidenOppdatering(minstAntallDagerSidenMottatt) ?: false

    companion object {
        private val TILLATTE_MOTTATTE_LA_BUC_02 = setOf(SedType.A012, SedType.X007, SedType.X009)
    }
}
