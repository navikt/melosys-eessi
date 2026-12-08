package no.nav.melosys.eessi.service.innsyn

import mu.KotlinLogging
import no.nav.melosys.eessi.repository.InnsynRepository
import no.nav.melosys.eessi.repository.InnsynRepository.SedHendelseRad
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime
import kotlin.time.measureTimedValue

private val log = KotlinLogging.logger { }

@Service
class InnsynService(
    private val innsynRepository: InnsynRepository,
    private val jsonMapper: JsonMapper
) {

    @Transactional(readOnly = true)
    fun hentInnsynForPerson(identer: Set<String>, arkivsaksnumre: Set<Long>): InnsynForPerson {
        val (rinasaker, varighet) = measureTimedValue { hentRinasaker(identer, arkivsaksnumre) }
        log.info { "Innsynsuttrekk: ${rinasaker.size} RINA-saker hentet på ${varighet.inWholeMilliseconds} ms" }

        return InnsynForPerson(
            omUttrekket = OmUttrekket(
                tidspunkt = OffsetDateTime.now(),
                kilder = KILDER,
                begrensninger = BEGRENSNINGER,
                andrePersoner = finnAndrePersoner(rinasaker, identer)
            ),
            rinasaker = rinasaker
        )
    }

    private fun hentRinasaker(identer: Set<String>, arkivsaksnumre: Set<Long>): List<InnsynRinasak> {
        val funnetVia: Map<Søk, Set<String>> = mapOf(
            Søk.ARKIVSAKSNUMMER to innsynRepository.finnRinasakerKobletTilArkivsaker(arkivsaksnumre),
            Søk.IDENTIFISERING to innsynRepository.finnRinasakerIdentifisertTil(identer),
            Søk.SED_HENDELSE to innsynRepository.finnRinasakerMedNavBruker(identer),
        )
        val rinasaker = funnetVia.values.flatten().toSortedSet()
        if (rinasaker.isEmpty()) return emptyList()

        val koblinger = innsynRepository.hentFagsakKoblinger(rinasaker).associateBy { it.rinaSaksnummer }
        val identifiseringer = innsynRepository.hentIdentifiseringer(rinasaker).associateBy { it.rinaSaksnummer }
        val oppgaver = innsynRepository.hentIdentifiseringsoppgaver(rinasaker).groupBy { it.rinaSaksnummer }
        val mottatte = innsynRepository.hentMottatteSedHendelser(rinasaker).groupBy { it.rinaSaksnummer }
        val sendte = innsynRepository.hentSendteSedHendelser(rinasaker).groupBy { it.rinaSaksnummer }
        val gamleMottatte = innsynRepository.hentGamleMottatteSeder(rinasaker).groupBy { it.sedHendelse.rinaSaksnummer }
        val journalposter = innsynRepository.hentJournalpostKoblinger(rinasaker).groupBy { it.rinaSaksnummer }

        // sed_mottatt_lager har verken ident eller RINA-saksnummer; SedLagerService lagrer sed_id fra hendelsen
        val rinasakForSedId = mottatte.values.flatten().mapNotNull { rad -> rad.sedId?.let { it to rad.rinaSaksnummer } }.toMap()
        val lagredeSeder = innsynRepository.hentLagredeSeder(rinasakForSedId.keys).groupBy { rinasakForSedId[it.sedId] }

        return rinasaker.map { rinaSaksnummer ->
            val kobling = koblinger[rinaSaksnummer]
            val identifisertIdent = identifiseringer[rinaSaksnummer]?.folkeregisterident
            val mottatteForSak = mottatte[rinaSaksnummer].orEmpty()
            val sendteForSak = sendte[rinaSaksnummer].orEmpty()
            val gamleForSak = gamleMottatte[rinaSaksnummer].orEmpty()

            InnsynRinasak(
                rinaSaksnummer = rinaSaksnummer,
                bucType = kobling?.bucType
                    ?: (mottatteForSak + sendteForSak + gamleForSak.map { it.sedHendelse }).firstNotNullOfOrNull { it.bucType },
                arkivsaksnummer = kobling?.arkivsaksnummer,
                funnetVia = funnetVia.filterValues { rinaSaksnummer in it }.keys.toList(),
                identifisering = when {
                    identifisertIdent == null -> Identifiseringsstatus.IKKE_IDENTIFISERT
                    identifisertIdent in identer -> Identifiseringsstatus.IDENTIFISERT_TIL_PERSONEN
                    else -> Identifiseringsstatus.IDENTIFISERT_TIL_ANNEN_PERSON
                },
                identifisertIdent = identifisertIdent,
                identifiseringsoppgaver = oppgaver[rinaSaksnummer].orEmpty().map { it.oppgaveId },
                mottatteSeder = mottatteForSak.map { it.tilMottattSed() },
                sendteSeder = sendteForSak.map { it.tilSendtSed() },
                mottatteSederFraGammelTabell = gamleForSak.map {
                    with(it.sedHendelse) {
                        GammelMottattSed(
                            sedType = sedType,
                            sedId = sedId,
                            rinaDokumentId = rinaDokumentId,
                            sedVersjon = rinaDokumentVersjon,
                            avsenderId = avsenderId,
                            avsenderNavn = avsenderNavn,
                            mottakerId = mottakerId,
                            mottakerNavn = mottakerNavn,
                            navBruker = navBruker,
                            identifisertIdent = it.identifisertIdent,
                            arkivsaksnummer = it.arkivsaksnummer,
                            journalpostId = it.journalpostId,
                            dokumentId = it.dokumentId,
                            identifiseringsoppgaveId = it.oppgaveId,
                            mottatt = mottatt
                        )
                    }
                },
                journalposter = journalposter[rinaSaksnummer].orEmpty().map {
                    JournalpostForSed(it.journalpostId, it.sedType, it.sedId, it.sedVersjon)
                },
                lagredeSeder = lagredeSeder[rinaSaksnummer].orEmpty().map {
                    LagretSed(it.sedId, it.lagringsårsak, it.lagret, jsonMapper.readTree(it.sedJson))
                }
            )
        }
    }

    private fun finnAndrePersoner(rinasaker: List<InnsynRinasak>, identer: Set<String>): List<AnnenPerson> {
        val søkteIdenter = identer.map { sammenlignbar(it) }.toSet()
        return rinasaker.flatMap { sak ->
            val navBrukere = sak.mottatteSeder.map { it.navBruker } + sak.sendteSeder.map { it.navBruker } +
                sak.mottatteSederFraGammelTabell.map { it.navBruker }
            val forekomster = listOf(sak.identifisertIdent to Identfelt.IDENTIFISERING) +
                navBrukere.map { it to Identfelt.NAV_BRUKER } +
                sak.mottatteSederFraGammelTabell.map { it.identifisertIdent to Identfelt.GAMMEL_IDENTIFISERING }
            forekomster.mapNotNull { (verdi, felt) ->
                verdi?.takeUnless { it.isBlank() || sammenlignbar(it) in søkteIdenter }?.let { it to Forekomst(sak.rinaSaksnummer, felt) }
            }
        }
            .groupBy({ it.first }, { it.second })
            .toSortedMap()
            .map { (ident, forekomster) -> AnnenPerson(ident, forekomster.distinct()) }
    }

    // Samme normalisering som søket på navBruker: har verdien sifre, teller bare sifrene
    private fun sammenlignbar(verdi: String): String =
        verdi.filter { it in '0'..'9' }.ifEmpty { verdi.trim() }

    private fun SedHendelseRad.tilMottattSed() = MottattSed(
        sedType = sedType,
        sedId = sedId,
        rinaDokumentId = rinaDokumentId,
        sedVersjon = rinaDokumentVersjon,
        avsenderId = avsenderId,
        avsenderNavn = avsenderNavn,
        mottakerId = mottakerId,
        mottakerNavn = mottakerNavn,
        navBruker = navBruker,
        journalpostId = journalpostId,
        mottatt = mottatt
    )

    private fun SedHendelseRad.tilSendtSed() = SendtSed(
        sedType = sedType,
        sedId = sedId,
        rinaDokumentId = rinaDokumentId,
        sedVersjon = rinaDokumentVersjon,
        avsenderId = avsenderId,
        avsenderNavn = avsenderNavn,
        mottakerId = mottakerId,
        mottakerNavn = mottakerNavn,
        navBruker = navBruker,
        journalpostId = journalpostId
    )

    companion object {
        val KILDER = listOf(
            "fagsak_rinasak_kobling",
            "buc_identifisert",
            "buc_identifisering_oppg",
            "sed_mottatt_hendelse",
            "sed_sendt_hendelse",
            "sed_mottatt",
            "journalpost_sed_kobling",
            "sed_mottatt_lager",
        )

        private const val ANDRE_PERSONER =
            "Uttrekket kan inneholde identer og SED-innhold om andre personer. En RINA-sak som er funnet via personen, " +
                "er med også når den er identifisert til en annen person (IDENTIFISERT_TIL_ANNEN_PERSON) eller en SED har " +
                "en annen person som bruker. Identene vises uten sladding. Identer som RINA-saken er identifisert til, eller " +
                "som står som bruker i en SED-hendelse, og som ikke var blant identene det ble søkt på, står under " +
                "andrePersoner med RINA-sak og felt. Det kan være utenlandske identer, og det kan være personens egne " +
                "identer hvis de ikke var blant identene det ble søkt på. Lagrede SED-er (lagredeSeder) kan også nevne " +
                "andre personer, for eksempel familiemedlemmer, uten at de står under andrePersoner, så de må leses. " +
                "NKS må vurdere opplysningene om andre personer før noe sendes til den som har bedt om innsyn. " +
                "melosys-eessi sjekker ikke adressebeskyttelse for andre personer. melosys-api markerer adressebeskyttelse " +
                "bare for personer melosys-api selv finner."

        val BEGRENSNINGER = listOf(
            "melosys-eessi lagrer ikke hvem som gjorde noe.",
            "Koblingen mellom RINA-sak og fødselsnummer (identifiseringen) har ikke tidspunkt.",
            "Sendte SED-er blir som regel ikke tatt vare på i melosys-eessi etter at de er journalført. " +
                "De ligger i Joark (vises i Gosys) og i RINA. De få sendte SED-ene som er med her, har ikke tidspunkt.",
            "SED-innholdet ligger i RINA og er journalført i Joark, og er ikke med her. " +
                "Bare SED-er melosys-eessi selv har lagret for tredjelandsborgere (sed_mottatt_lager) er med. " +
                "De er lagret fordi personen ikke ble identifisert og SED-en ikke har gyldig norsk fødsels- eller d-nummer. " +
                "En lagret SED er bare med når RINA-saken er funnet gjennom de andre søkene.",
            "RINA-saker er søkt på arkivsaksnumrene fra melosys-api, på identifiseringen, på fødsels- eller d-nummeret " +
                "i SED-hendelsene og på personen SED-en ble identifisert til i den gamle tabellen for mottatte SED-er " +
                "(sed_mottatt). Treff i den gamle tabellen står som SED_HENDELSE under funnetVia, også når treffet er " +
                "på identifiseringen. En RINA-sak som ikke er koblet til en av sakene, ikke er identifisert til personen " +
                "og ikke har personen som bruker i en SED-hendelse, er ikke funnet.",
            ANDRE_PERSONER,
            "Tekniske data er ikke med: feilkøen (kafka_dlq), behandlingsflagg, tellere for nye forsøk og versjonsnumre. " +
                "Feilkøen kan inneholde personopplysninger.",
        )
    }
}
