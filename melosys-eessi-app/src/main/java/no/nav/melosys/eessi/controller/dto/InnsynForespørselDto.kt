package no.nav.melosys.eessi.controller.dto

import io.swagger.v3.oas.annotations.media.Schema

data class InnsynForespørselDto(
    @field:Schema(description = "Folkeregisteridentene (fødsels- og d-numre) melosys-api søkte på")
    val identer: List<String?> = emptyList(),
    @field:Schema(description = "Arkivsaksnumrene (fagsak.gsak_saksnummer) for sakene der personen er bruker")
    val arkivsaksnumre: List<String?> = emptyList()
) {
    // Spring logger body med toString på debug-nivå
    override fun toString() = "InnsynForespørselDto(${identer.size} identer, ${arkivsaksnumre.size} arkivsaksnumre)"
}
