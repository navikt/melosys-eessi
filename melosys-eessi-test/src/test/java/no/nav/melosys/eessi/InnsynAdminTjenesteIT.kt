package no.nav.melosys.eessi

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.IThrowableProxy
import ch.qos.logback.core.read.ListAppender
import com.ninjasquad.springmockk.MockkSpyBean
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import no.nav.melosys.eessi.controller.InnsynAdminTjeneste
import no.nav.melosys.eessi.kafka.consumers.SedHendelse
import no.nav.melosys.eessi.models.BucIdentifisert
import no.nav.melosys.eessi.models.BucType
import no.nav.melosys.eessi.models.FagsakRinasakKobling
import no.nav.melosys.eessi.models.SedKontekst
import no.nav.melosys.eessi.models.SedMottatt
import no.nav.melosys.eessi.models.SedMottattHendelse
import no.nav.melosys.eessi.models.SedSendtHendelse
import no.nav.melosys.eessi.repository.BucIdentifisertRepository
import no.nav.melosys.eessi.repository.FagsakRinasakKoblingRepository
import no.nav.melosys.eessi.repository.InnsynRepository
import no.nav.melosys.eessi.repository.SedMottattHendelseRepository
import no.nav.melosys.eessi.repository.SedMottattRepository
import no.nav.melosys.eessi.repository.SedSendtHendelseRepository
import no.nav.security.mock.oauth2.MockOAuth2Server
import no.nav.security.mock.oauth2.token.DefaultOAuth2TokenCallback
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import tools.jackson.databind.JsonNode

/**
 * Innsynsuttrekket ende til ende: tilgang, svar med alle delene, operationId i spesifikasjonen konsollen leser,
 * og at identene aldri havner i loggen eller i et feilsvar.
 */
@AutoConfigureMockMvc
class InnsynAdminTjenesteIT : ComponentTestBaseKotlin() {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var mockOAuth2Server: MockOAuth2Server

    @Autowired
    private lateinit var jdbc: NamedParameterJdbcTemplate

    @MockkSpyBean
    private lateinit var innsynRepository: InnsynRepository

    @Autowired
    private lateinit var fagsakRinasakKoblingRepository: FagsakRinasakKoblingRepository

    @Autowired
    private lateinit var bucIdentifisertRepository: BucIdentifisertRepository

    @Autowired
    private lateinit var sedMottattHendelseRepository: SedMottattHendelseRepository

    @Autowired
    private lateinit var sedSendtHendelseRepository: SedSendtHendelseRepository

    @Suppress("DEPRECATION")
    @Autowired
    private lateinit var sedMottattRepository: SedMottattRepository

    @Value("\${melosys.admin.driftsgruppe}")
    private lateinit var driftsgruppeId: String

    @Value("\${melosys.admin.console-klient-id}")
    private lateinit var consoleKlientId: String

    private val logg = ListAppender<ILoggingEvent>()
    private val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger

    @BeforeEach
    fun fangLogg() {
        logg.start()
        rootLogger.addAppender(logg)
    }

    @AfterEach
    fun ryddOpp() {
        rootLogger.detachAppender(logg)
        logg.stop()
        listOf(
            "delete from fagsak_rinasak_kobling where rina_saksnummer like '8462%'",
            "delete from buc_identifisert where rina_saksnummer like '8462%'",
            "delete from buc_identifisering_oppg where rina_saksnummer like '8462%'",
            "delete from sed_mottatt_hendelse where sed_hendelse ->> 'rinaSakId' like '8462%'",
            "delete from sed_sendt_hendelse where sed_hendelse ->> 'rinaSakId' like '8462%'",
            "delete from sed_mottatt where sed_hendelse ->> 'rinaSakId' like '8462%'",
            "delete from journalpost_sed_kobling where rina_saksnummer like '8462%'",
            "delete from sed_mottatt_lager where sed_id like '8462%'",
        ).forEach { jdbc.update(it, emptyMap<String, Any>()) }
    }

    @Test
    fun `svaret har alle delene, og identene står ikke i loggen, heller ikke på debug-nivå`() {
        lagPersonMedRinasaker()
        val springLogger = LoggerFactory.getLogger("org.springframework") as Logger
        val nivå = springLogger.level
        springLogger.level = Level.DEBUG

        val respons = try {
            hentInnsyn(GYLDIG_BODY, personToken())
        } finally {
            springLogger.level = nivå
        }

        respons.status shouldBe 200
        val svar = jsonMapper.readTree(respons.contentAsString)
        val rinasaker = svar["rinasaker"].values().associateBy { it["rinaSaksnummer"].asString() }
        assertSoftly {
            rinasaker.keys.sorted() shouldContainExactly listOf("846201", "846202", "846203", "846204")
            rinasaker.getValue("846201")["funnetVia"].tekster() shouldContainExactly listOf("ARKIVSAKSNUMMER")
            rinasaker.getValue("846202")["funnetVia"].tekster() shouldContainExactly listOf("IDENTIFISERING")
            rinasaker.getValue("846203")["funnetVia"].tekster() shouldContainExactly listOf("SED_HENDELSE")
            rinasaker.getValue("846204")["funnetVia"].tekster() shouldContainExactly listOf("SED_HENDELSE")

            with(rinasaker.getValue("846201")) {
                this["arkivsaksnummer"].asLong() shouldBe ARKIVSAKSNUMMER
                this["bucType"].asString() shouldBe "LA_BUC_02"
                this["sendteSeder"].values().single()["journalpostId"].asString() shouldBe "8462-JP-S"
            }
            with(rinasaker.getValue("846202")) {
                this["identifisering"].asString() shouldBe "IDENTIFISERT_TIL_PERSONEN"
                this["identifisertIdent"].asString() shouldBe DNR
                this["identifiseringsoppgaver"].tekster() shouldContainExactly listOf("8462-OPPG")
                this["mottatteSeder"].values().single()["mottatt"].asString() shouldBe "2025-03-04T10:15:30"
                this["journalposter"].values().single()["journalpostId"].asString() shouldBe "8462-JP-M"
                this["lagredeSeder"].values().single()["sed"]["sedType"].asString() shouldBe "A003"
            }
            rinasaker.getValue("846203")["mottatteSeder"].values().single()["navBruker"].asString() shouldBe FNR
            rinasaker.getValue("846204")["mottatteSederFraGammelTabell"].values().single()["identifisertIdent"].asString() shouldBe FNR

            svar["omUttrekket"]["begrensninger"].tekster().shouldNotBeEmpty()
            svar["omUttrekket"]["kilder"].tekster() shouldContainExactly listOf(
                "fagsak_rinasak_kobling", "buc_identifisert", "buc_identifisering_oppg", "sed_mottatt_hendelse",
                "sed_sendt_hendelse", "sed_mottatt", "journalpost_sed_kobling", "sed_mottatt_lager"
            )
            feltnavn(svar).filter { it in TEKNISKE_FELT }.shouldBeEmpty()
        }
        loggenHarIkkeIdenter()
    }

    @Test
    fun `RINA-sak identifisert til en annen person viser identen og lister personen under andrePersoner`() {
        fagsakRinasakKoblingRepository.saveAndFlush(FagsakRinasakKobling("846205", ARKIVSAKSNUMMER, BucType.LA_BUC_02))
        bucIdentifisertRepository.saveAndFlush(BucIdentifisert(rinaSaksnummer = "846205", folkeregisterident = ANNEN))
        sedMottattHendelseRepository.saveAndFlush(
            SedMottattHendelse.builder().sedHendelse(sedHendelse("846205", "8462-M5", navBruker = ANNEN_FORMATERT)).build()
        )
        sedSendtHendelseRepository.saveAndFlush(
            SedSendtHendelse.builder().sedHendelse(sedHendelse("846205", "8462-S5", navBruker = UTENLANDSK_PIN)).build()
        )
        @Suppress("DEPRECATION")
        sedMottattRepository.saveAndFlush(
            SedMottatt(sedHendelse = sedHendelse("846205", "8462-G5", navBruker = null), sedKontekst = SedKontekst(navIdent = ANNEN))
        )

        val respons = hentInnsyn("""{"identer": ["$FNR"], "arkivsaksnumre": ["$ARKIVSAKSNUMMER"]}""", personToken())

        respons.status shouldBe 200
        val svar = jsonMapper.readTree(respons.contentAsString)
        val sak = svar["rinasaker"].values().single { it["rinaSaksnummer"].asString() == "846205" }
        assertSoftly {
            sak["identifisering"].asString() shouldBe "IDENTIFISERT_TIL_ANNEN_PERSON"
            sak["identifisertIdent"]?.asString() shouldBe ANNEN
            sak["mottatteSeder"].values().single()["navBruker"].asString() shouldBe ANNEN_FORMATERT
            sak["mottatteSederFraGammelTabell"].values().single()["identifisertIdent"].asString() shouldBe ANNEN

            val andrePersoner = svar["omUttrekket"]["andrePersoner"]?.values().orEmpty()
            andrePersoner.flatMap { person ->
                person["forekomster"].values().map { Triple(person["ident"].asString(), it["rinaSaksnummer"].asString(), it["felt"].asString()) }
            } shouldContainExactly listOf(
                Triple(ANNEN_FORMATERT, "846205", "NAV_BRUKER"),
                Triple(ANNEN, "846205", "IDENTIFISERING"),
                Triple(ANNEN, "846205", "GAMMEL_IDENTIFISERING"),
                Triple(UTENLANDSK_PIN, "846205", "NAV_BRUKER"),
            )

            val begrensning = svar["omUttrekket"]["begrensninger"].tekster().filter { "andre personer" in it }
            begrensning.size shouldBe 1
            begrensning.forEach { tekst ->
                listOf("andrePersoner", "NKS", "lagredeSeder", "må leses", "adressebeskyttelse", "melosys-api").forEach { tekst shouldContain it }
            }
        }
        loggenHarIkkeIdenter()
    }

    @Test
    fun `maskintoken avvises med 403`() {
        lagPersonMedRinasaker()

        val respons = hentInnsyn(GYLDIG_BODY, maskinToken())

        respons.status shouldBe 403
        respons.contentAsString shouldContain InnsynAdminTjeneste.MASKINKALL_AVVIST
        svarOgLoggHarIkkeIdenter(respons)
    }

    @Test
    fun `ugyldig body gir 400 uten identer i svar og logg`() {
        val ugyldigeBodyer = listOf(
            """{"identer": ["$FNR", "$DNR"x], "arkivsaksnumre": []}""",
            """{"identer": "$FNR", "arkivsaksnumre": []}""",
            """{"identer": [{"ident": "$FNR"}]}""",
            """{"identer": ["$FNR", "${DNR}0"]}""",
            """{"identer": ["$FNR", null]}""",
            """{"identer": [], "arkivsaksnumre": ["555"]}""",
            """{"identer": ["$FNR"], "arkivsaksnumre": ["$DNR-sak"]}""",
            """["$FNR"]""",
            """$FNR""",
            "",
        )

        assertSoftly {
            ugyldigeBodyer.forEach { body ->
                withClue(body) {
                    val respons = hentInnsyn(body, personToken())
                    respons.status shouldBe 400
                    svarOgLoggHarIkkeIdenter(respons)
                }
            }
        }
    }

    @Test
    fun `arkivsaksnummer med fortegn gir 400`() {
        assertSoftly {
            listOf("+$ARKIVSAKSNUMMER", "-5").forEach { arkivsaksnummer ->
                withClue(arkivsaksnummer) {
                    val respons = hentInnsyn("""{"identer": ["$FNR"], "arkivsaksnumre": ["$arkivsaksnummer"]}""", personToken())
                    respons.status shouldBe 400
                    respons.contentAsString shouldContain InnsynAdminTjeneste.UGYLDIGE_ARKIVSAKSNUMRE
                }
            }
        }
    }

    @Test
    fun `databasefeil gir 500 uten identer i svar og logg`() {
        every { innsynRepository.finnRinasakerIdentifisertTil(any()) } throws
            DataAccessResourceFailureException("Feil ved søk på $FNR og $DNR")

        val respons = hentInnsyn(GYLDIG_BODY, personToken())

        respons.status shouldBe 500
        respons.contentAsString shouldContain InnsynAdminTjeneste.TEKNISK_FEIL
        svarOgLoggHarIkkeIdenter(respons)
        logg.list.map { it.formattedMessage }.any { it.contains("DataAccessResourceFailureException") } shouldBe true
    }

    @Test
    fun `spesifikasjonen konsollen leser har operationId hentInnsynForPerson uten suffiks`() {
        val spesifikasjon = jsonMapper.readTree(mockMvc.perform(get("/api-docs/admin")).andReturn().response.contentAsString)

        spesifikasjon["paths"]["/api/admin/innsyn/person"]["post"]["operationId"].asString() shouldBe "hentInnsynForPerson"
        spesifikasjon["paths"].properties()
            .flatMap { (_, sti) -> sti.properties().mapNotNull { (_, operasjon) -> operasjon["operationId"]?.asString() } }
            .filter { it.startsWith("hentInnsynForPerson") } shouldContainExactly listOf("hentInnsynForPerson")
    }

    private fun lagPersonMedRinasaker() {
        // Funnet via arkivsaksnummeret
        oppdater("insert into fagsak_rinasak_kobling values ('846201', $ARKIVSAKSNUMMER, 'LA_BUC_02')")
        oppdater("insert into sed_sendt_hendelse (sed_hendelse, journalpost_id) values (cast(:h as jsonb), '8462-JP-S')", "h" to hendelse("846201", "8462-S1", "A003", null))

        // Funnet via identifiseringen (d-nummer), med oppgave, journalpost og lagret SED
        oppdater("insert into buc_identifisert (rina_saksnummer, folkeregisterident) values ('846202', '$DNR')")
        oppdater("insert into buc_identifisering_oppg (rina_saksnummer, oppgave_id, versjon) values ('846202', '8462-OPPG', 2)")
        oppdater(
            "insert into sed_mottatt_hendelse (sed_hendelse, journalpost_id, publisert_kafka, mottatt_dato, endret_dato, skal_journalfoeres) " +
                "values (cast(:h as jsonb), '8462-JP-M', true, '2025-03-04 10:15:30', '2025-03-05 08:00:00', true)",
            "h" to hendelse("846202", "8462-M1", "A003", null)
        )
        oppdater("insert into journalpost_sed_kobling values ('8462-JP-M', '846202', '8462-M1', '1', 'LA_BUC_02', 'A003')")
        oppdater(
            "insert into sed_mottatt_lager (sed_id, sed, storage_reason) values ('8462-M1', cast(:sed as jsonb), 'TREDJELANDSBORGER 7403')",
            "sed" to """{"sedType": "A003", "sedVer": "2", "nav": {"bruker": {"person": {"pin": [{"identifikator": "$FNR"}]}}}}"""
        )

        // Funnet via fødselsnummeret i SED-hendelsen
        oppdater(
            "insert into sed_mottatt_hendelse (sed_hendelse, mottatt_dato) values (cast(:h as jsonb), '2025-03-04 10:15:30')",
            "h" to hendelse("846203", "8462-M2", "A001", FNR)
        )

        // Funnet via identifiseringen i den gamle sed_mottatt
        oppdater(
            "insert into sed_mottatt (sed_hendelse, sed_kontekst, versjon, mottatt_dato, feilede_forsok, feilet, ferdig) " +
                "values (cast(:h as jsonb), cast(:k as jsonb), 3, '2021-09-22 12:00:00', 2, false, true)",
            "h" to hendelse("846204", "8462-G1", "A009", null),
            "k" to """{"forsoktIdentifisert": true, "navIdent": "$FNR", "journalpostID": "8462-JP-G", "publisertKafka": true}"""
        )
    }

    private fun hendelse(rina: String, sedId: String, sedType: String, navBruker: String?) = """
        {"id": 9, "sedId": "$sedId", "sektorKode": "LA", "bucType": "LA_BUC_02", "rinaSakId": "$rina",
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

    private fun hentInnsyn(body: String, token: String): MockHttpServletResponse =
        mockMvc.perform(
            post("/api/admin/innsyn/person")
                .header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .content(body)
        ).andReturn().response

    private fun svarOgLoggHarIkkeIdenter(respons: MockHttpServletResponse) {
        IDENTER.forEach { respons.contentAsString shouldNotContain it }
        loggenHarIkkeIdenter()
    }

    private fun loggenHarIkkeIdenter() {
        logg.list.shouldNotBeEmpty()
        val tekst = logg.list.joinToString("\n") { hendelse ->
            listOfNotNull(hendelse.formattedMessage, hendelse.throwableProxy?.let(::unntakstekst)).joinToString("\n")
        }
        IDENTER.forEach { tekst shouldNotContain it }
    }

    private fun unntakstekst(proxy: IThrowableProxy): String =
        generateSequence(proxy) { it.cause }.joinToString("\n") { "${it.className}: ${it.message}" }

    private fun feltnavn(node: JsonNode): List<String> = when {
        node.isObject -> node.properties().flatMap { (navn, verdi) -> listOf(navn) + feltnavn(verdi) }
        node.isArray -> node.values().flatMap { feltnavn(it) }
        else -> emptyList()
    }

    private fun JsonNode.tekster(): List<String> = values().map { it.asString() }

    private fun personToken() = token(mapOf("NAVident" to "Z990000", "groups" to listOf(driftsgruppeId)))

    private fun maskinToken() = token(mapOf("idtyp" to "app"))

    private fun token(claims: Map<String, Any>): String =
        mockOAuth2Server.issueToken(
            "issuer1",
            consoleKlientId,
            DefaultOAuth2TokenCallback(
                issuerId = "issuer1",
                subject = "testbruker",
                audience = listOf("dumbdumb"),
                claims = mapOf("oid" to "test-oid", "azp" to consoleKlientId) + claims
            )
        ).serialize()

    companion object {
        private const val FNR = "28826510007"
        private const val DNR = "64868610091"
        private const val ANNEN = "06838010049"
        private const val ANNEN_FORMATERT = "068380 10049"
        private const val UTENLANDSK_PIN = "19650828-1234"
        private val IDENTER = listOf(FNR, DNR, ANNEN, ANNEN_FORMATERT)
        private const val ARKIVSAKSNUMMER = 846200L
        private val GYLDIG_BODY = """{"identer": ["$FNR", "$DNR"], "arkivsaksnumre": ["$ARKIVSAKSNUMMER"]}"""
        private val TEKNISKE_FELT = setOf(
            "id", "versjon", "feiledeForsok", "feilede_forsok", "feilet", "ferdig", "publisertKafka", "publisert_kafka",
            "skalJournalfoeres", "skal_journalfoeres", "forsoktIdentifisert", "endretDato", "sistEndretDato", "endret_dato"
        )
    }
}
