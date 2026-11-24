package no.nav.melosys.eessi.service.mottak

import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.verify
import no.nav.melosys.eessi.integration.PersonFasade
import no.nav.melosys.eessi.integration.oppgave.HentOppgaveDto
import no.nav.melosys.eessi.integration.saf.SafConsumer
import no.nav.melosys.eessi.models.BucIdentifiseringOppg
import no.nav.melosys.eessi.models.exception.IntegrationException
import no.nav.melosys.eessi.repository.BucIdentifiseringOppgRepository
import no.nav.melosys.eessi.repository.SedMottattHendelseRepository
import no.nav.melosys.eessi.service.eux.EuxService
import no.nav.melosys.eessi.service.journalfoering.OpprettInngaaendeJournalpostService
import no.nav.melosys.eessi.service.oppgave.OppgaveService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
class IdentifiseringsoppgaveServiceTest {

    @MockK
    private lateinit var euxService: EuxService

    @MockK
    private lateinit var personFasade: PersonFasade

    @MockK
    private lateinit var opprettInngaaendeJournalpostService: OpprettInngaaendeJournalpostService

    @MockK
    private lateinit var oppgaveService: OppgaveService

    @MockK
    private lateinit var sedMottattHendelseRepository: SedMottattHendelseRepository

    @MockK
    private lateinit var bucIdentifiseringOppgRepository: BucIdentifiseringOppgRepository

    @MockK
    private lateinit var safConsumer: SafConsumer

    private lateinit var identifiseringsoppgaveService: IdentifiseringsoppgaveService

    @BeforeEach
    fun setup() {
        identifiseringsoppgaveService = IdentifiseringsoppgaveService(
            euxService,
            personFasade,
            opprettInngaaendeJournalpostService,
            oppgaveService,
            sedMottattHendelseRepository,
            bucIdentifiseringOppgRepository,
            safConsumer
        )
    }

    @Test
    fun `finnAapenOppgave stopper ved foerste aapne oppgave`() {
        every { bucIdentifiseringOppgRepository.findByRinaSaksnummer(RINA_SAKSNUMMER) } returns mutableSetOf(
            BucIdentifiseringOppg(1L, RINA_SAKSNUMMER, "1111", 1),
            BucIdentifiseringOppg(2L, RINA_SAKSNUMMER, "2222", 1)
        )
        every { oppgaveService.hentOppgave("1111") } returns HentOppgaveDto().apply { status = "OPPRETTET" }
        every { oppgaveService.hentOppgave("2222") } throws IntegrationException("Oppgave svarte 500")

        identifiseringsoppgaveService.finnÅpenOppgave(RINA_SAKSNUMMER)?.oppgaveId shouldBe "1111"

        verify(exactly = 0) { oppgaveService.hentOppgave("2222") }
    }

    companion object {
        private const val RINA_SAKSNUMMER = "12313213"
    }
}
