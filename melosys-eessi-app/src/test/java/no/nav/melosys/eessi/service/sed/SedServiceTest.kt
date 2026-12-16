package no.nav.melosys.eessi.service.sed

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.CapturingSlot
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.nav.melosys.eessi.controller.dto.OpprettBucOgSedDtoV2
import no.nav.melosys.eessi.controller.dto.SedDataDto
import no.nav.melosys.eessi.controller.dto.VedleggReferanse
import no.nav.melosys.eessi.models.BucType
import no.nav.melosys.eessi.models.FagsakRinasakKobling
import no.nav.melosys.eessi.models.SedType
import no.nav.melosys.eessi.models.SedVedlegg
import no.nav.melosys.eessi.models.buc.Action
import no.nav.melosys.eessi.models.buc.BUC
import no.nav.melosys.eessi.models.buc.Document
import no.nav.melosys.eessi.models.exception.IntegrationException
import no.nav.melosys.eessi.models.exception.MappingException
import no.nav.melosys.eessi.models.exception.NotFoundException
import no.nav.melosys.eessi.models.exception.PreconditionFailedException
import no.nav.melosys.eessi.models.sed.SED
import no.nav.melosys.eessi.service.eux.EuxService
import no.nav.melosys.eessi.service.eux.OpprettBucOgSedResponse
import no.nav.melosys.eessi.service.saksrelasjon.SaksrelasjonService
import no.nav.melosys.eessi.service.sed.mapper.SedMapperFactory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Paths
import java.util.*

@ExtendWith(MockKExtension::class)
class SedServiceTest {

    @MockK
    lateinit var euxService: EuxService

    @MockK
    lateinit var saksrelasjonService: SaksrelasjonService

    @MockK
    lateinit var safConsumer: no.nav.melosys.eessi.integration.saf.SafConsumer

    private val sedMapperFactory = SedMapperFactory()

    lateinit var sendSedService: SedService

    private val RINA_ID = "aabbcc"

    @BeforeEach
    fun setup() {
        sendSedService = SedService(
            euxService, saksrelasjonService, 0L, JsonFieldMasker(
                JsonMapper.builder().build(), org.springframework.mock.env.MockEnvironment()
            ), safConsumer, sedMapperFactory
        )
    }

    @Test
    fun `opprettBucOgSed - forvent Rina case id`() {
        val sedData = SedDataStub.getStub()
        val vedleggReferanse = VedleggReferanse("journalpostId", "dokumentId", "tittel")
        val pdfBytes = "pdf".toByteArray()

        every { safConsumer.hentDokument(vedleggReferanse.journalpostId, vedleggReferanse.dokumentId) } returns pdfBytes
        every { euxService.opprettBucOgSed(any(), any(), any(), any()) } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.hentRinaUrl(any()) } returns "URL"
        every { saksrelasjonService.lagreKobling(any(), any(), any()) } returns mockk<FagsakRinasakKobling>()
        every { euxService.sendSed(any(), any(), any()) } returns Unit

        val sedDto = sendSedService.opprettBucOgSed(
            OpprettBucOgSedDtoV2(
                bucType = BucType.LA_BUC_01,
                sedDataDto = sedData,
                vedlegg = listOf(vedleggReferanse),
                sendAutomatisk = true,
                oppdaterEksisterende = false
            )
        )

        verify {
            euxService.opprettBucOgSed(
                BucType.LA_BUC_01,
                sedData.mottakerIder!!,
                any(),
                listOf(SedVedlegg("tittel", pdfBytes))
            )
        }
        sedDto.rinaSaksnummer shouldBe RINA_ID
    }

    @Test
    fun `opprettBucOgSedV2 - forvent Rina case id`() {
        val sedData = SedDataStub.getStub()
        val vedleggReferanse = VedleggReferanse(
            journalpostId = "12345",
            dokumentId = "67890",
            tittel = "tittel"
        )
        val pdfBytes = "pdf".toByteArray()

        every { safConsumer.hentDokument(vedleggReferanse.journalpostId, vedleggReferanse.dokumentId) } returns pdfBytes
        every { euxService.opprettBucOgSed(any(), any(), any(), any()) } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.hentRinaUrl(any()) } returns "URL"
        every { saksrelasjonService.lagreKobling(any(), any(), any()) } returns mockk<FagsakRinasakKobling>()
        every { euxService.sendSed(any(), any(), any()) } returns Unit

        val opprettBucOgSedDtoV2 = OpprettBucOgSedDtoV2(
            bucType = BucType.LA_BUC_01,
            sedDataDto = sedData,
            vedlegg = listOf(vedleggReferanse),
            sendAutomatisk = true,
            oppdaterEksisterende = false
        )

        val sedDto = sendSedService.opprettBucOgSed(opprettBucOgSedDtoV2)

        verify { euxService.opprettBucOgSed(
            opprettBucOgSedDtoV2.bucType,
            opprettBucOgSedDtoV2.sedDataDto.mottakerIder!!,
            any(),
            listOf(SedVedlegg(tittel = vedleggReferanse.tittel, innhold = pdfBytes))
        ) }
        sedDto.rinaSaksnummer shouldBe RINA_ID
    }

    @Test
    fun `opprettBucOgSed - Kosovo statsborgerskap beholdes som XK`() {
        val sedCapturingSlot = CapturingSlot<SED>()
        val vedleggReferanse = VedleggReferanse("journalpostId", "dokumentId", "tittel")
        val pdfBytes = "pdf".toByteArray()

        every { safConsumer.hentDokument(vedleggReferanse.journalpostId, vedleggReferanse.dokumentId) } returns pdfBytes
        every {
            euxService.opprettBucOgSed(
                any(),
                any(),
                capture(sedCapturingSlot),
                any()
            )
        } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.hentRinaUrl(any()) } returns "URL"
        every { saksrelasjonService.lagreKobling(any(), any(), any()) } returns mockk<FagsakRinasakKobling>()
        every { euxService.sendSed(any(), any(), any()) } returns Unit

        sendSedService.opprettBucOgSed(
            OpprettBucOgSedDtoV2(
                sedDataDto = sedDataDto("mock/sedA009-Kosovo.json"),
                bucType = BucType.LA_BUC_01,
                vedlegg = listOf(vedleggReferanse),
                sendAutomatisk = true,
                oppdaterEksisterende = false
            )
        )

        sedCapturingSlot.captured.nav
            .shouldNotBeNull()
            .bruker.shouldNotBeNull()
            .person.shouldNotBeNull()
            .statsborgerskap.shouldNotBeNull().shouldHaveSize(1).single().shouldNotBeNull()
            .land shouldBe LandkodeMapper.KOSOVO_LANDKODE_ISO2
    }

    @Test
    fun `opprettBucOgSed - send Sed kaster exception, forvent slett Buc og Sakrelasjon`() {
        val sedData = SedDataStub.getStub()

        every { euxService.opprettBucOgSed(any(), any(), any(), any()) } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.sendSed(any(), any(), any()) } throws IntegrationException("")
        every { euxService.slettBUC(RINA_ID) } returns Unit
        every { saksrelasjonService.lagreKobling(any(), any(), any()) } returns mockk<FagsakRinasakKobling>()
        every { saksrelasjonService.slettVedRinaId(RINA_ID) } returns Unit

        shouldThrow<IntegrationException> {
            sendSedService.opprettBucOgSed(
                OpprettBucOgSedDtoV2(
                    bucType = BucType.LA_BUC_02,
                    sedDataDto = sedData,
                    vedlegg = emptyList(),
                    sendAutomatisk = true,
                    oppdaterEksisterende = false
                )
            )
        }

        verify { euxService.slettBUC(RINA_ID) }
        verify { saksrelasjonService.slettVedRinaId(RINA_ID) }
    }

    @Test
    fun `opprettBucOgSed - slettBUC feiler med NotFoundException, forvent at saksrelasjon fortsatt slettes`() {
        val sedData = SedDataStub.getStub()

        every { euxService.opprettBucOgSed(any(), any(), any(), any()) } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.sendSed(any(), any(), any()) } throws IntegrationException("Sending failed")
        every { euxService.slettBUC(RINA_ID) } throws NotFoundException("BUC not found")
        every { saksrelasjonService.lagreKobling(any(), any(), any()) } returns mockk<FagsakRinasakKobling>()
        every { saksrelasjonService.slettVedRinaId(RINA_ID) } returns Unit

        shouldThrow<IntegrationException> {
            sendSedService.opprettBucOgSed(
                OpprettBucOgSedDtoV2(
                    bucType = BucType.LA_BUC_02,
                    sedDataDto = sedData,
                    vedlegg = emptyList(),
                    sendAutomatisk = true,
                    oppdaterEksisterende = false
                )
            )
        }.message shouldBe "Sending failed"

        verify { euxService.slettBUC(RINA_ID) }
        verify { saksrelasjonService.slettVedRinaId(RINA_ID) }
    }

    @Test
    fun `opprettBucOgSed - slettBUC feiler med PRECONDITION_FAILED, forvent at saksrelasjon fortsatt slettes`() {
        val sedData = SedDataStub.getStub()

        every { euxService.opprettBucOgSed(any(), any(), any(), any()) } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.sendSed(any(), any(), any()) } throws IntegrationException("Sending failed")
        every { euxService.slettBUC(RINA_ID) } throws PreconditionFailedException("412 fra eux: PRECONDITION_FAILED")
        every { saksrelasjonService.lagreKobling(any(), any(), any()) } returns mockk<FagsakRinasakKobling>()
        every { saksrelasjonService.slettVedRinaId(RINA_ID) } returns Unit

        shouldThrow<IntegrationException> {
            sendSedService.opprettBucOgSed(
                OpprettBucOgSedDtoV2(
                    bucType = BucType.LA_BUC_02,
                    sedDataDto = sedData,
                    vedlegg = emptyList(),
                    sendAutomatisk = true,
                    oppdaterEksisterende = false
                )
            )
        }.message shouldBe "Sending failed"

        verify { euxService.slettBUC(RINA_ID) }
        verify { saksrelasjonService.slettVedRinaId(RINA_ID) }
    }

    @Test
    fun `opprettBucOgSed - bruker med sensitive opplysninger, forvent sett SakSensitiv`() {
        val sedData = SedDataStub.getStub().apply {
            bruker.harSensitiveOpplysninger = true
        }

        every { euxService.opprettBucOgSed(any(), any(), any(), any()) } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.hentRinaUrl(any()) } returns "URL"
        every {
            saksrelasjonService.lagreKobling(
                123,
                RINA_ID,
                BucType.LA_BUC_02
            )
        } returns mockk<FagsakRinasakKobling>()
        every { euxService.settSakSensitiv(RINA_ID) } returns Unit
        every { euxService.sendSed(RINA_ID, "123", SedType.A003.name) } returns Unit

        val sedDto = sendSedService.opprettBucOgSed(
            OpprettBucOgSedDtoV2(
                bucType = BucType.LA_BUC_02,
                sedDataDto = sedData,
                vedlegg = emptyList(),
                sendAutomatisk = true,
                oppdaterEksisterende = false
            )
        )

        sedDto.rinaSaksnummer shouldBe RINA_ID
        verify { euxService.settSakSensitiv(RINA_ID) }
    }

    @Test
    fun `opprettBucOgSed oppdaterer eksisterende SED uten å hente vedlegg fra SAF`() {
        val gsakSaksnummer = 123L
        val sedDataDto = SedDataStub.getStub().apply { this.gsakSaksnummer = gsakSaksnummer }

        val fagsakRinasakKobling = FagsakRinasakKobling(
            rinaSaksnummer = RINA_ID,
            gsakSaksnummer = gsakSaksnummer,
            bucType = BucType.LA_BUC_02
        )

        every { saksrelasjonService.finnVedGsakSaksnummerOgBucType(gsakSaksnummer, BucType.LA_BUC_02) } returns listOf(
            fagsakRinasakKobling
        )

        val buc = BUC(
            id = RINA_ID,
            bucVersjon = "v4.",
            status = "open",
            documents = listOf(
                Document(id = "docid12314", status = "empty", type = SedType.A003.name),
                Document(id = "docid321", status = "sent", type = SedType.A003.name)
            ),
            actions = listOf(
                Action(documentId = "docid12314", operation = "update"),
                Action(documentId = "docid321", operation = "update")
            )
        )

        every { euxService.finnBUC(RINA_ID) } returns Optional.of(buc)
        every { euxService.oppdaterSed(RINA_ID, "docid321", any()) } returns Unit
        every { euxService.sendSed(RINA_ID, "docid321", SedType.A003.name) } returns Unit
        every { euxService.hentRinaUrl(RINA_ID) } returns "URL"

        sendSedService.opprettBucOgSed(
            OpprettBucOgSedDtoV2(
                bucType = BucType.LA_BUC_02,
                sedDataDto = sedDataDto,
                vedlegg = listOf(VedleggReferanse("123", "456", "vedlegg")),
                sendAutomatisk = true,
                oppdaterEksisterende = true
            )
        )

        verify { euxService.oppdaterSed(eq(RINA_ID), eq("docid321"), any()) }
        verify(exactly = 0) { safConsumer.hentDokument(any(), any()) }
        verify(exactly = 0) { euxService.opprettBucOgSed(any(), any(), any(), any()) }
        verify { euxService.sendSed(any(), any(), any()) }
    }

    @Test
    fun `opprettBucOgSed oppretter ikke BUC når henting av andre vedlegg feiler`() {
        val request = OpprettBucOgSedDtoV2(
            bucType = BucType.LA_BUC_01,
            sedDataDto = SedDataStub.getStub(),
            vedlegg = listOf(VedleggReferanse("123", "1", "første"), VedleggReferanse("123", "2", "andre")),
            sendAutomatisk = true
        )
        val feil = IntegrationException("Feil fra SAF")
        every { safConsumer.hentDokument("123", "1") } returns byteArrayOf(1)
        every { safConsumer.hentDokument("123", "2") } throws feil

        shouldThrow<IntegrationException> { sendSedService.opprettBucOgSed(request) } shouldBe feil

        verify(exactly = 1) { safConsumer.hentDokument("123", "1") }
        verify(exactly = 0) { euxService.opprettBucOgSed(any(), any(), any(), any()) }
    }

    @Test
    fun `opprettBucOgSed - ingen Gsak Saksnummer, forvent MappingException`() {
        val sedData = SedDataStub.getStub().apply { gsakSaksnummer = null }
        val vedleggReferanse = VedleggReferanse("journalpostId", "dokumentId", "tittel")

        shouldThrow<MappingException> {
            sendSedService.opprettBucOgSed(
                OpprettBucOgSedDtoV2(
                    bucType = BucType.LA_BUC_04,
                    sedDataDto = sedData,
                    vedlegg = listOf(vedleggReferanse),
                    sendAutomatisk = true,
                    oppdaterEksisterende = false
                )
            )
        }.message shouldContain "GsakId er påkrevd"
        verify(exactly = 0) { safConsumer.hentDokument(any(), any()) }
    }

    @Test
    fun `opprettBucOgSed - LA_BUC_01, forvent opprett ny Buc og Sed med URL`() {
        val sedData = SedDataStub.getStub()

        every { euxService.opprettBucOgSed(any(), any(), any(), any()) } returns OpprettBucOgSedResponse(RINA_ID, "123")
        every { euxService.hentRinaUrl(any()) } returns "URL"
        every { saksrelasjonService.lagreKobling(any(), any(), any()) } returns mockk<FagsakRinasakKobling>()

        val response = sendSedService.opprettBucOgSed(
            OpprettBucOgSedDtoV2(
                bucType = BucType.LA_BUC_01,
                sedDataDto = sedData,
                vedlegg = emptyList(),
                sendAutomatisk = false,
                oppdaterEksisterende = false
            )
        )

        verify { euxService.opprettBucOgSed(any(), any(), any(), any()) }
        verify { euxService.hentRinaUrl(RINA_ID) }
        verify(exactly = 0) { euxService.sendSed(any(), any(), any()) }

        response.rinaSaksnummer shouldBe RINA_ID
        response.rinaUrl shouldBe "URL"
    }

    @Test
    fun `send på eksisterende Buc, forvent metodekall`() {
        val buc = BUC(
            bucVersjon = "v4.1",
            actions = listOf(
                Action("A001", "A001", "111", "Read"),
                Action("A009", "A009", "222", "Create")
            )
        )

        every { euxService.hentBuc(any()) } returns buc
        every { euxService.opprettOgSendSed(any(), any()) } returns Unit

        val sedDataDto = SedDataStub.getStub()
        sendSedService.sendPåEksisterendeBuc(sedDataDto, "123", SedType.A009)

        verify { euxService.hentBuc(any()) }
        verify { euxService.opprettOgSendSed(any(), any()) }
    }

    @Test
    fun `sendPåEksisterendeBuc - SED allerede sendt, hopper over opprettelse`() {
        val buc = BUC(
            bucVersjon = "v4.1",
            documents = listOf(
                Document(id = "sed-123", type = SedType.A012.name, status = "sent", direction = "OUT")
            ),
            actions = listOf(
                Action("A012", "A012", "222", "Create")
            )
        )

        every { euxService.hentBuc(any()) } returns buc

        val sedDataDto = SedDataStub.getStub()
        sendSedService.sendPåEksisterendeBuc(sedDataDto, "123", SedType.A012)

        verify { euxService.hentBuc(any()) }
        verify(exactly = 0) { euxService.opprettOgSendSed(any(), any()) }
        verify(exactly = 0) { euxService.sendSed(any(), any(), any()) }
    }

    @Test
    fun `sendPåEksisterendeBuc - SED finnes som utkast, sender eksisterende`() {
        val buc = BUC(
            bucVersjon = "v4.1",
            documents = listOf(
                Document(id = "sed-456", type = SedType.A011.name, status = "new", direction = "OUT")
            ),
            actions = listOf(
                Action("A011", "A011", "222", "Create")
            )
        )

        every { euxService.hentBuc(any()) } returns buc
        every { euxService.sendSed(any(), any(), any()) } returns Unit

        val sedDataDto = SedDataStub.getStub()
        sendSedService.sendPåEksisterendeBuc(sedDataDto, "123", SedType.A011)

        verify { euxService.hentBuc(any()) }
        verify(exactly = 0) { euxService.opprettOgSendSed(any(), any()) }
        verify { euxService.sendSed("123", "sed-456", SedType.A011.name) }
    }

    @Test
    fun `sendPåEksisterendeBuc - innkommende SED av samme type ignoreres, oppretter ny`() {
        val buc = BUC(
            bucVersjon = "v4.1",
            documents = listOf(
                Document(id = "sed-789", type = SedType.A012.name, status = "received", direction = "IN")
            ),
            actions = listOf(
                Action("A012", "A012", "222", "Create")
            )
        )

        every { euxService.hentBuc(any()) } returns buc
        every { euxService.opprettOgSendSed(any(), any()) } returns Unit

        val sedDataDto = SedDataStub.getStub()
        sendSedService.sendPåEksisterendeBuc(sedDataDto, "123", SedType.A012)

        verify { euxService.opprettOgSendSed(any(), any()) }
    }

    @Test
    fun `genererPdfFraSed, forvent kall`() {
        val sedDataDto = SedDataStub.getStub()
        val mockPdf = "vi later som om dette er en pdf".toByteArray()

        every { euxService.genererPdfFraSed(any()) } returns mockPdf

        val pdf = sendSedService.genererPdfFraSed(sedDataDto, SedType.A001)

        verify { euxService.genererPdfFraSed(any()) }
        pdf shouldBe mockPdf
    }

    private fun sedDataDto(jsonFile: String): SedDataDto =
        JsonMapper.builder().build().readValue(
            Files.readString(
                Paths.get(
                    requireNotNull(SedDataStub::class.java.classLoader.getResource(jsonFile)).toURI()
                )
            ),
            SedDataDto::class.java
        )
}
