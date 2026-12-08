package no.nav.melosys.eessi.repository

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import no.nav.melosys.eessi.config.JacksonConfig
import no.nav.melosys.eessi.kafka.consumers.SedHendelse
import no.nav.melosys.eessi.models.SedKontekst
import no.nav.melosys.eessi.models.SedMottatt
import no.nav.melosys.eessi.models.SedMottattHendelse
import no.nav.melosys.eessi.models.SedSendtHendelse
import no.nav.melosys.eessi.service.innsyn.AnnenPerson
import no.nav.melosys.eessi.service.innsyn.Forekomst
import no.nav.melosys.eessi.service.innsyn.Identfelt
import no.nav.melosys.eessi.service.innsyn.Identifiseringsstatus
import no.nav.melosys.eessi.service.innsyn.InnsynRinasak
import no.nav.melosys.eessi.service.innsyn.InnsynService
import no.nav.melosys.eessi.service.innsyn.Søk
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.test.context.TestPropertySource

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(
    locations = ["classpath:application-test.yaml"],
    properties = ["spring.datasource.url=jdbc:tc:postgresql:11:///postgres"]
)
@Import(InnsynRepository::class, InnsynService::class, JacksonConfig::class)
class InnsynRepositoryTest(
    @Autowired private val innsynService: InnsynService,
    @Autowired private val jdbc: NamedParameterJdbcTemplate,
    @Autowired private val sedMottattHendelseRepository: SedMottattHendelseRepository,
    @Autowired private val sedSendtHendelseRepository: SedSendtHendelseRepository,
    @Suppress("DEPRECATION") @Autowired private val sedMottattRepository: SedMottattRepository
) {

    @BeforeEach
    fun lagTestdata() {
        // Fødselsnummeret og d-nummeret hver på sin RINA-sak
        lagIdentifisering("1001", DNR)
        lagIdentifiseringsoppgave("1001", "OPPG-1")
        lagMottattHendelse("1001", "SED-1001-A", "A003", navBruker = null, journalpostId = "JP-1")
        lagLagretSed("SED-1001-A")

        lagMottattHendelse("1002", "SED-1002-A", "A001", navBruker = FNR, journalpostId = "JP-2")
        lagSendtHendelse("1002", "SED-1002-B", "A002", navBruker = FNR, journalpostId = "JP-3")

        // Bare koblet til en av sakene hennes
        lagFagsakKobling("1003", ARKIVSAKSNUMMER, "LA_BUC_04")
        lagSendtHendelse("1003", "SED-1003-A", "A009", navBruker = null, journalpostId = null)

        // Den gamle tabellen: identifisert i sed_kontekst, og bruker i hendelsen
        lagGammelMottattSed("1004", "SED-1004-A", navBruker = null, kontekstIdent = FNR)
        lagGammelMottattSed("1005", "SED-1005-A", navBruker = DNR, kontekstIdent = null)

        // Funnet via hendelsen, men identifisert til en annen
        lagMottattHendelse("1006", "SED-1006-A", "A003", navBruker = FNR, journalpostId = null)
        lagIdentifisering("1006", ANNEN)

        // En annen persons RINA-sak, koblet til en sak som ikke er sendt med
        lagFagsakKobling("2001", 999L, "LA_BUC_02")
        lagIdentifisering("2001", ANNEN)
        lagMottattHendelse("2001", "SED-2001-A", "A003", navBruker = ANNEN, journalpostId = "JP-9")
        lagSendtHendelse("2001", "SED-2001-B", "A004", navBruker = ANNEN, journalpostId = null)
        lagGammelMottattSed("2001", "SED-2001-C", navBruker = ANNEN, kontekstIdent = ANNEN)
        lagLagretSed("SED-2001-A")
    }

    @Test
    fun `finner RINA-saker via arkivsaksnummer, identifisering og SED-hendelser, ikke andres`() {
        val rinasaker = hent()

        rinasaker.map { it.rinaSaksnummer } shouldContainExactly listOf("1001", "1002", "1003", "1004", "1005", "1006")
        rinasaker.sak("1001").funnetVia shouldContainExactly listOf(Søk.IDENTIFISERING)
        rinasaker.sak("1002").funnetVia shouldContainExactly listOf(Søk.SED_HENDELSE)
        rinasaker.sak("1003").funnetVia shouldContainExactly listOf(Søk.ARKIVSAKSNUMMER)
        rinasaker.sak("1004").funnetVia shouldContainExactly listOf(Søk.SED_HENDELSE)
        rinasaker.sak("1005").funnetVia shouldContainExactly listOf(Søk.SED_HENDELSE)
    }

    @Test
    fun `søker bare på identene og arkivsaksnumrene som sendes med`() {
        hent(identer = setOf(DNR), arkivsaksnumre = emptySet()).map { it.rinaSaksnummer } shouldContainExactly listOf("1001", "1005")
        hent(identer = setOf(FNR), arkivsaksnumre = emptySet()).map { it.rinaSaksnummer } shouldContainExactly listOf("1002", "1004", "1006")
        hent(identer = setOf(UKJENT), arkivsaksnumre = setOf(ARKIVSAKSNUMMER)).map { it.rinaSaksnummer } shouldContainExactly listOf("1003")
        hent(identer = setOf(UKJENT), arkivsaksnumre = emptySet()).shouldBeEmpty()
    }

    @Test
    fun `identifiseringen viser om saken er identifisert til personen`() {
        val rinasaker = hent()

        with(rinasaker.sak("1001")) {
            identifisering shouldBe Identifiseringsstatus.IDENTIFISERT_TIL_PERSONEN
            identifisertIdent shouldBe DNR
            identifiseringsoppgaver shouldContainExactly listOf("OPPG-1")
        }
        with(rinasaker.sak("1006")) {
            identifisering shouldBe Identifiseringsstatus.IDENTIFISERT_TIL_ANNEN_PERSON
            identifisertIdent shouldBe ANNEN
        }
        rinasaker.sak("1002").identifisering shouldBe Identifiseringsstatus.IKKE_IDENTIFISERT
        rinasaker.sak("1002").identifisertIdent.shouldBeNull()
    }

    @Test
    fun `andrePersoner lister bare andre personer på RINA-sakene som er funnet`() {
        innsynService.hentInnsynForPerson(setOf(FNR, DNR), setOf(ARKIVSAKSNUMMER)).omUttrekket.andrePersoner shouldContainExactly
            listOf(AnnenPerson(ANNEN, listOf(Forekomst("1006", Identfelt.IDENTIFISERING))))

        innsynService.hentInnsynForPerson(setOf(FNR), emptySet()).omUttrekket.andrePersoner shouldContainExactly
            listOf(AnnenPerson(ANNEN, listOf(Forekomst("1006", Identfelt.IDENTIFISERING))))

        innsynService.hentInnsynForPerson(setOf(DNR), emptySet()).omUttrekket.andrePersoner.shouldBeEmpty()
    }

    @Test
    fun `andrePersoner lister andre personer som bruker i sendte SED-er, også med utenlandsk ident`() {
        sedSendtHendelseRepository.saveAndFlush(
            SedSendtHendelse.builder().sedHendelse(sedHendelse("1002", "SED-1002-C", navBruker = ANNEN_2)).build()
        )
        sedSendtHendelseRepository.saveAndFlush(
            SedSendtHendelse.builder().sedHendelse(sedHendelse("1002", "SED-1002-D", navBruker = UTENLANDSK_PIN)).build()
        )

        innsynService.hentInnsynForPerson(setOf(FNR, DNR), setOf(ARKIVSAKSNUMMER)).omUttrekket.andrePersoner shouldContainExactly listOf(
            AnnenPerson(ANNEN, listOf(Forekomst("1006", Identfelt.IDENTIFISERING))),
            AnnenPerson(UTENLANDSK_PIN, listOf(Forekomst("1002", Identfelt.NAV_BRUKER))),
            AnnenPerson(ANNEN_2, listOf(Forekomst("1002", Identfelt.NAV_BRUKER))),
        )
    }

    @Test
    fun `andrePersoner lister utenlandsk ident i mottatte SED-er, men aldri personens egne identer`() {
        sedMottattHendelseRepository.saveAndFlush(
            SedMottattHendelse.builder().sedHendelse(sedHendelse("1003", "SED-1003-B", navBruker = UTENLANDSK_PIN)).build()
        )
        sedMottattHendelseRepository.saveAndFlush(
            SedMottattHendelse.builder().sedHendelse(sedHendelse("1003", "SED-1003-C", navBruker = "258684 10186")).build()
        )
        sedSendtHendelseRepository.saveAndFlush(
            SedSendtHendelse.builder().sedHendelse(sedHendelse("1003", "SED-1003-D", navBruker = "648686-10091")).build()
        )

        innsynService.hentInnsynForPerson(setOf(FNR, DNR), setOf(ARKIVSAKSNUMMER)).omUttrekket.andrePersoner shouldContainExactly listOf(
            AnnenPerson(ANNEN, listOf(Forekomst("1006", Identfelt.IDENTIFISERING))),
            AnnenPerson(UTENLANDSK_PIN, listOf(Forekomst("1003", Identfelt.NAV_BRUKER))),
        )
    }

    @Test
    fun `begrensningen om andre personer sier hva andrePersoner inneholder`() {
        val tekst = innsynService.hentInnsynForPerson(setOf(FNR), emptySet()).omUttrekket.begrensninger.single { "andrePersoner" in it }

        tekst shouldNotContain "fødsels- eller d-num"
        tekst shouldContain "Identer som RINA-saken er identifisert til, eller som står som bruker i en SED-hendelse, " +
            "og som ikke var blant identene det ble søkt på, står under andrePersoner"
        tekst shouldContain "utenlandske identer"
        tekst shouldContain "personens egne identer hvis de ikke var blant identene det ble søkt på"
    }

    @Test
    fun `tar med SED-hendelsene på RINA-saken`() {
        val rinasaker = hent()

        with(rinasaker.sak("1002")) {
            bucType shouldBe "LA_BUC_01"
            mottatteSeder.map { Triple(it.sedId, it.journalpostId, it.navBruker) } shouldContainExactly listOf(Triple("SED-1002-A", "JP-2", FNR))
            mottatteSeder.single().mottatt shouldBe MOTTATT
            sendteSeder.map { Triple(it.sedId, it.journalpostId, it.sedType) } shouldContainExactly listOf(Triple("SED-1002-B", "JP-3", "A002"))
        }
        with(rinasaker.sak("1003")) {
            bucType shouldBe "LA_BUC_04"
            arkivsaksnummer shouldBe ARKIVSAKSNUMMER
            sendteSeder.map { it.sedId } shouldContainExactly listOf("SED-1003-A")
        }
    }

    @Test
    fun `tar med treff i den gamle sed_mottatt med identifiseringen fra sed_kontekst`() {
        with(hent().sak("1004").mottatteSederFraGammelTabell.single()) {
            sedId shouldBe "SED-1004-A"
            identifisertIdent shouldBe FNR
            arkivsaksnummer shouldBe "777"
            journalpostId shouldBe "JP-GAMMEL"
            dokumentId shouldBe "DOK-1"
            identifiseringsoppgaveId shouldBe "OPPG-GAMMEL"
            mottatt shouldBe MOTTATT
        }
        hent().sak("1005").mottatteSederFraGammelTabell.single().navBruker shouldBe DNR
    }

    @Test
    fun `lagret SED kobles via sed_id til hendelsen på RINA-saken`() {
        val rinasaker = hent()

        with(rinasaker.sak("1001").lagredeSeder.single()) {
            sedId shouldBe "SED-1001-A"
            lagringsårsak shouldBe "TREDJELANDSBORGER 7403"
            sed.get("sedType").asString() shouldBe "A003"
        }
        rinasaker.flatMap { it.lagredeSeder }.map { it.sedId } shouldContainExactlyInAnyOrder listOf("SED-1001-A")
    }

    @Test
    fun `journalpostkoblingene tas med`() {
        lagJournalpostKobling("JP-2", "1002", "SED-1002-A", "A001")

        hent().sak("1002").journalposter.map { it.journalpostId } shouldContainExactly listOf("JP-2")
    }

    @Test
    fun `finner SED-hendelser der fødselsnummeret er formatert`() {
        sedMottattHendelseRepository.saveAndFlush(
            SedMottattHendelse.builder().sedHendelse(sedHendelse("3001", "SED-3001-A", navBruker = "258684 10186")).build()
        )
        sedSendtHendelseRepository.saveAndFlush(
            SedSendtHendelse.builder().sedHendelse(sedHendelse("3002", "SED-3002-A", navBruker = "258684-10186")).build()
        )
        sedMottattRepository.saveAndFlush(
            SedMottatt(sedHendelse = sedHendelse("3003", "SED-3003-A", navBruker = "25.86.84 101 86"), sedKontekst = SedKontekst())
        )
        sedMottattRepository.saveAndFlush(
            SedMottatt(sedHendelse = sedHendelse("3004", "SED-3004-A", navBruker = null), sedKontekst = SedKontekst(navIdent = "258684 10186"))
        )

        val rinasaker = hent(identer = setOf(FNR), arkivsaksnumre = emptySet())

        rinasaker.map { it.rinaSaksnummer } shouldContainExactly listOf("1002", "1004", "1006", "3001", "3002", "3003", "3004")
        listOf("3001", "3002", "3003", "3004").forEach { rinasaker.sak(it).funnetVia shouldContainExactly listOf(Søk.SED_HENDELSE) }
    }

    @Test
    fun `begrensningene forklarer sendte SED-er, lagrede SED-er og søket i den gamle tabellen`() {
        val begrensninger = innsynService.hentInnsynForPerson(setOf(FNR), emptySet()).omUttrekket.begrensninger

        begrensninger.single { it.startsWith("Sendte SED-er") } shouldBe
            "Sendte SED-er blir som regel ikke tatt vare på i melosys-eessi etter at de er journalført. " +
            "De ligger i Joark (vises i Gosys) og i RINA. De få sendte SED-ene som er med her, har ikke tidspunkt."
        begrensninger.single { it.startsWith("SED-innholdet") } shouldContain
            "En lagret SED er bare med når RINA-saken er funnet gjennom de andre søkene."
        begrensninger.single { it.startsWith("RINA-saker er søkt") } shouldContain
            "på personen SED-en ble identifisert til i den gamle tabellen for mottatte SED-er (sed_mottatt)"
        begrensninger.single { it.startsWith("RINA-saker er søkt") } shouldContain
            "Treff i den gamle tabellen står som SED_HENDELSE under funnetVia, også når treffet er på identifiseringen."
        hent(identer = setOf(FNR), arkivsaksnumre = emptySet()).sak("1004").funnetVia shouldContainExactly listOf(Søk.SED_HENDELSE)
    }

    private fun hent(identer: Set<String> = setOf(FNR, DNR), arkivsaksnumre: Set<Long> = setOf(ARKIVSAKSNUMMER)) =
        innsynService.hentInnsynForPerson(identer, arkivsaksnumre).rinasaker

    private fun List<InnsynRinasak>.sak(rinaSaksnummer: String) = single { it.rinaSaksnummer == rinaSaksnummer }

    private fun lagFagsakKobling(rina: String, gsak: Long, bucType: String) = oppdater(
        "insert into fagsak_rinasak_kobling (rina_saksnummer, gsak_saksnummer, buc_type) values (:rina, :gsak, :bucType)",
        "rina" to rina, "gsak" to gsak, "bucType" to bucType
    )

    private fun lagIdentifisering(rina: String, ident: String) = oppdater(
        "insert into buc_identifisert (rina_saksnummer, folkeregisterident) values (:rina, :ident)",
        "rina" to rina, "ident" to ident
    )

    private fun lagIdentifiseringsoppgave(rina: String, oppgaveId: String) = oppdater(
        "insert into buc_identifisering_oppg (rina_saksnummer, oppgave_id, versjon) values (:rina, :oppgaveId, 3)",
        "rina" to rina, "oppgaveId" to oppgaveId
    )

    private fun lagMottattHendelse(rina: String, sedId: String, sedType: String, navBruker: String?, journalpostId: String?) = oppdater(
        """
        insert into sed_mottatt_hendelse (sed_hendelse, journalpost_id, publisert_kafka, mottatt_dato, endret_dato)
        values (cast(:hendelse as jsonb), :journalpostId, true, :mottatt, :mottatt)
        """,
        "hendelse" to sedHendelseJson(rina, sedId, sedType, navBruker), "journalpostId" to journalpostId, "mottatt" to MOTTATT
    )

    private fun lagSendtHendelse(rina: String, sedId: String, sedType: String, navBruker: String?, journalpostId: String?) = oppdater(
        "insert into sed_sendt_hendelse (sed_hendelse, journalpost_id) values (cast(:hendelse as jsonb), :journalpostId)",
        "hendelse" to sedHendelseJson(rina, sedId, sedType, navBruker), "journalpostId" to journalpostId
    )

    private fun lagGammelMottattSed(rina: String, sedId: String, navBruker: String?, kontekstIdent: String?) = oppdater(
        """
        insert into sed_mottatt (sed_hendelse, sed_kontekst, versjon, mottatt_dato, endret_dato, feilede_forsok, feilet, ferdig)
        values (cast(:hendelse as jsonb), cast(:kontekst as jsonb), 2, :mottatt, :mottatt, 1, false, true)
        """,
        "hendelse" to sedHendelseJson(rina, sedId, "A009", navBruker),
        "kontekst" to """
            {"forsoktIdentifisert": true, "navIdent": ${kontekstIdent?.let { "\"$it\"" }}, "journalpostID": "JP-GAMMEL",
             "dokumentID": "DOK-1", "gsakSaksnummer": "777", "oppgaveID": "OPPG-GAMMEL", "publisertKafka": true}
        """,
        "mottatt" to MOTTATT
    )

    private fun lagLagretSed(sedId: String) = oppdater(
        "insert into sed_mottatt_lager (sed_id, sed, storage_reason) values (:sedId, cast(:sed as jsonb), 'TREDJELANDSBORGER 7403')",
        "sedId" to sedId, "sed" to """{"sedType": "A003", "sedVer": "2", "nav": {"bruker": {"person": {"fornavn": "Test"}}}}"""
    )

    private fun lagJournalpostKobling(journalpostId: String, rina: String, sedId: String, sedType: String) = oppdater(
        """
        insert into journalpost_sed_kobling (journalpost_id, rina_saksnummer, sed_id, sed_versjon, buc_type, sed_type)
        values (:journalpostId, :rina, :sedId, '1', 'LA_BUC_01', :sedType)
        """,
        "journalpostId" to journalpostId, "rina" to rina, "sedId" to sedId, "sedType" to sedType
    )

    private fun sedHendelseJson(rina: String, sedId: String, sedType: String, navBruker: String?) = """
        {"id": 1, "sedId": "$sedId", "sektorKode": "LA", "bucType": "${BUC_TYPE[sedType]}", "rinaSakId": "$rina",
         "avsenderId": "SE:1", "avsenderNavn": "Försäkringskassan", "mottakerId": "NO:NAVAT07", "mottakerNavn": "NAV",
         "rinaDokumentId": "dok-$sedId", "rinaDokumentVersjon": "1", "sedType": "$sedType",
         "navBruker": ${navBruker?.let { "\"$it\"" }}}
    """

    private fun sedHendelse(rina: String, sedId: String, navBruker: String?) = SedHendelse.builder()
        .sedId(sedId).sektorKode("LA").bucType("LA_BUC_02").rinaSakId(rina).avsenderId("SE:1").mottakerId("NO:NAVAT07")
        .rinaDokumentId("dok-$sedId").rinaDokumentVersjon("1").sedType("A003").navBruker(navBruker)
        .build()

    private fun oppdater(sql: String, vararg parametre: Pair<String, Any?>) {
        jdbc.update(sql, mapOf(*parametre))
    }

    companion object {
        private const val FNR = "25868410186"
        private const val DNR = "64868610091"
        private const val ANNEN = "06838010049"
        private const val ANNEN_2 = "30856910039"
        private const val UTENLANDSK_PIN = "19650828-1234"
        private const val UKJENT = "28826510007"
        private const val ARKIVSAKSNUMMER = 555L
        private val MOTTATT = java.time.LocalDateTime.of(2025, 3, 4, 10, 15, 30)
        private val BUC_TYPE = mapOf(
            "A001" to "LA_BUC_01", "A002" to "LA_BUC_01", "A003" to "LA_BUC_02",
            "A004" to "LA_BUC_02", "A009" to "LA_BUC_04"
        )
    }
}
