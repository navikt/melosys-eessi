package no.nav.melosys.eessi.repository

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.LocalDateTime
import java.time.OffsetDateTime

/**
 * Spørringer for innsynsuttrekket. Listene sendes som én text[]-parameter (`= any(...)`),
 * så tomme lister gir gyldig SQL.
 */
@Repository
class InnsynRepository(private val jdbc: NamedParameterJdbcTemplate) {

    fun finnRinasakerKobletTilArkivsaker(arkivsaksnumre: Collection<Long>): Set<String> =
        jdbc.queryForList(
            "select rina_saksnummer from fagsak_rinasak_kobling where gsak_saksnummer = any(cast(:arkivsaksnumre as bigint[]))",
            mapOf("arkivsaksnumre" to arkivsaksnumre.toTypedArray()),
            String::class.java
        ).filterNotNull().toSet()

    fun finnRinasakerIdentifisertTil(identer: Collection<String>): Set<String> =
        jdbc.queryForList(
            "select rina_saksnummer from buc_identifisert where folkeregisterident = any(cast(:identer as text[]))",
            mapOf("identer" to identer.toTypedArray()),
            String::class.java
        ).filterNotNull().toSet()

    // navBruker er teksten fra SED-en og kan være formatert (mellomrom, bindestrek), så bare sifrene sammenlignes
    fun finnRinasakerMedNavBruker(identer: Collection<String>): Set<String> =
        jdbc.queryForList(
            """
            select sed_hendelse ->> 'rinaSakId' from sed_mottatt_hendelse where ${sifre("sed_hendelse ->> 'navBruker'")} = any(cast(:identer as text[]))
            union
            select sed_hendelse ->> 'rinaSakId' from sed_sendt_hendelse where ${sifre("sed_hendelse ->> 'navBruker'")} = any(cast(:identer as text[]))
            union
            select sed_hendelse ->> 'rinaSakId' from sed_mottatt
            where ${sifre("sed_hendelse ->> 'navBruker'")} = any(cast(:identer as text[]))
               or ${sifre("sed_kontekst ->> 'navIdent'")} = any(cast(:identer as text[]))
            """,
            mapOf("identer" to identer.toTypedArray()),
            String::class.java
        ).filterNotNull().toSet()

    fun hentFagsakKoblinger(rinasaker: Collection<String>): List<FagsakKoblingRad> =
        jdbc.query(
            "select rina_saksnummer, gsak_saksnummer, buc_type from fagsak_rinasak_kobling where rina_saksnummer = any(cast(:rinasaker as text[]))",
            mapOf("rinasaker" to rinasaker.toTypedArray())
        ) { rs, _ ->
            FagsakKoblingRad(
                rinaSaksnummer = rs.getString("rina_saksnummer"),
                arkivsaksnummer = rs.getLong("gsak_saksnummer"),
                bucType = rs.getString("buc_type")
            )
        }

    fun hentIdentifiseringer(rinasaker: Collection<String>): List<IdentifiseringRad> =
        jdbc.query(
            "select rina_saksnummer, folkeregisterident from buc_identifisert where rina_saksnummer = any(cast(:rinasaker as text[]))",
            mapOf("rinasaker" to rinasaker.toTypedArray())
        ) { rs, _ -> IdentifiseringRad(rs.getString("rina_saksnummer"), rs.getString("folkeregisterident")) }

    fun hentIdentifiseringsoppgaver(rinasaker: Collection<String>): List<IdentifiseringsoppgaveRad> =
        jdbc.query(
            "select rina_saksnummer, oppgave_id from buc_identifisering_oppg where rina_saksnummer = any(cast(:rinasaker as text[])) order by id",
            mapOf("rinasaker" to rinasaker.toTypedArray())
        ) { rs, _ -> IdentifiseringsoppgaveRad(rs.getString("rina_saksnummer"), rs.getString("oppgave_id")) }

    // Uttrykket matcher indeksen idx_sed_mottatt_rina_saksnummer (sed_hendelse -> 'rinaSakId')
    fun hentMottatteSedHendelser(rinasaker: Collection<String>): List<SedHendelseRad> =
        jdbc.query(
            """
            select $SED_HENDELSE_FELT, journalpost_id, mottatt_dato
            from sed_mottatt_hendelse
            where sed_hendelse -> 'rinaSakId' = any(array(select to_jsonb(r) from unnest(cast(:rinasaker as text[])) r))
            order by mottatt_dato, id
            """,
            mapOf("rinasaker" to rinasaker.toTypedArray())
        ) { rs, _ -> sedHendelseRad(rs, rs.getString("journalpost_id"), rs.getObject("mottatt_dato", LocalDateTime::class.java)) }

    fun hentSendteSedHendelser(rinasaker: Collection<String>): List<SedHendelseRad> =
        jdbc.query(
            """
            select $SED_HENDELSE_FELT, journalpost_id
            from sed_sendt_hendelse
            where sed_hendelse ->> 'rinaSakId' = any(cast(:rinasaker as text[]))
            order by id
            """,
            mapOf("rinasaker" to rinasaker.toTypedArray())
        ) { rs, _ -> sedHendelseRad(rs, rs.getString("journalpost_id"), mottatt = null) }

    fun hentGamleMottatteSeder(rinasaker: Collection<String>): List<GammelMottattSedRad> =
        jdbc.query(
            """
            select $SED_HENDELSE_FELT, mottatt_dato,
                   sed_kontekst ->> 'navIdent' as kontekst_nav_ident,
                   sed_kontekst ->> 'gsakSaksnummer' as kontekst_gsak_saksnummer,
                   sed_kontekst ->> 'journalpostID' as kontekst_journalpost_id,
                   sed_kontekst ->> 'dokumentID' as kontekst_dokument_id,
                   sed_kontekst ->> 'oppgaveID' as kontekst_oppgave_id
            from sed_mottatt
            where sed_hendelse ->> 'rinaSakId' = any(cast(:rinasaker as text[]))
            order by mottatt_dato, id
            """,
            mapOf("rinasaker" to rinasaker.toTypedArray())
        ) { rs, _ ->
            GammelMottattSedRad(
                sedHendelse = sedHendelseRad(rs, journalpostId = null, mottatt = rs.getObject("mottatt_dato", LocalDateTime::class.java)),
                identifisertIdent = rs.getString("kontekst_nav_ident"),
                arkivsaksnummer = rs.getString("kontekst_gsak_saksnummer"),
                journalpostId = rs.getString("kontekst_journalpost_id"),
                dokumentId = rs.getString("kontekst_dokument_id"),
                oppgaveId = rs.getString("kontekst_oppgave_id")
            )
        }

    fun hentJournalpostKoblinger(rinasaker: Collection<String>): List<JournalpostKoblingRad> =
        jdbc.query(
            """
            select rina_saksnummer, journalpost_id, sed_id, sed_versjon, sed_type
            from journalpost_sed_kobling
            where rina_saksnummer = any(cast(:rinasaker as text[]))
            order by journalpost_id
            """,
            mapOf("rinasaker" to rinasaker.toTypedArray())
        ) { rs, _ ->
            JournalpostKoblingRad(
                rinaSaksnummer = rs.getString("rina_saksnummer"),
                journalpostId = rs.getString("journalpost_id"),
                sedId = rs.getString("sed_id"),
                sedVersjon = rs.getString("sed_versjon"),
                sedType = rs.getString("sed_type")
            )
        }

    fun hentLagredeSeder(sedIder: Collection<String>): List<LagretSedRad> =
        jdbc.query(
            """
            select sed_id, storage_reason, created_at, sed::text as sed
            from sed_mottatt_lager
            where sed_id = any(cast(:sedIder as text[]))
            order by created_at, id
            """,
            mapOf("sedIder" to sedIder.toTypedArray())
        ) { rs, _ ->
            LagretSedRad(
                sedId = rs.getString("sed_id"),
                lagringsårsak = rs.getString("storage_reason"),
                lagret = rs.getObject("created_at", OffsetDateTime::class.java),
                sedJson = rs.getString("sed")
            )
        }

    private fun sifre(uttrykk: String) = "regexp_replace($uttrykk, '\\D', '', 'g')"

    private fun sedHendelseRad(rs: ResultSet, journalpostId: String?, mottatt: LocalDateTime?) = SedHendelseRad(
        rinaSaksnummer = rs.getString("rina_sak_id"),
        bucType = rs.getString("buc_type"),
        sedType = rs.getString("sed_type"),
        sedId = rs.getString("sed_id"),
        rinaDokumentId = rs.getString("rina_dokument_id"),
        rinaDokumentVersjon = rs.getString("rina_dokument_versjon"),
        avsenderId = rs.getString("avsender_id"),
        avsenderNavn = rs.getString("avsender_navn"),
        mottakerId = rs.getString("mottaker_id"),
        mottakerNavn = rs.getString("mottaker_navn"),
        navBruker = rs.getString("nav_bruker"),
        journalpostId = journalpostId,
        mottatt = mottatt
    )

    data class FagsakKoblingRad(val rinaSaksnummer: String, val arkivsaksnummer: Long, val bucType: String)

    data class IdentifiseringRad(val rinaSaksnummer: String, val folkeregisterident: String)

    data class IdentifiseringsoppgaveRad(val rinaSaksnummer: String, val oppgaveId: String)

    data class SedHendelseRad(
        val rinaSaksnummer: String?,
        val bucType: String?,
        val sedType: String?,
        val sedId: String?,
        val rinaDokumentId: String?,
        val rinaDokumentVersjon: String?,
        val avsenderId: String?,
        val avsenderNavn: String?,
        val mottakerId: String?,
        val mottakerNavn: String?,
        val navBruker: String?,
        val journalpostId: String?,
        val mottatt: LocalDateTime?
    )

    data class GammelMottattSedRad(
        val sedHendelse: SedHendelseRad,
        val identifisertIdent: String?,
        val arkivsaksnummer: String?,
        val journalpostId: String?,
        val dokumentId: String?,
        val oppgaveId: String?
    )

    data class JournalpostKoblingRad(
        val rinaSaksnummer: String,
        val journalpostId: String,
        val sedId: String,
        val sedVersjon: String,
        val sedType: String
    )

    data class LagretSedRad(val sedId: String, val lagringsårsak: String, val lagret: OffsetDateTime?, val sedJson: String)

    companion object {
        private val SED_HENDELSE_FELT = listOf(
            "rinaSakId" to "rina_sak_id",
            "bucType" to "buc_type",
            "sedType" to "sed_type",
            "sedId" to "sed_id",
            "rinaDokumentId" to "rina_dokument_id",
            "rinaDokumentVersjon" to "rina_dokument_versjon",
            "avsenderId" to "avsender_id",
            "avsenderNavn" to "avsender_navn",
            "mottakerId" to "mottaker_id",
            "mottakerNavn" to "mottaker_navn",
            "navBruker" to "nav_bruker",
        ).joinToString(", ") { (felt, kolonne) -> "sed_hendelse ->> '$felt' as $kolonne" }
    }
}
