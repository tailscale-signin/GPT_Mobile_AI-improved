/*
 * Contextual pronunciation adapted from pronuncia-pt 0.4.6.
 * Copyright 2026 José Rui, Apache-2.0; fd2e21827959961551d08c158453f70aca65ab57.
 */
package dev.chungjungsoo.gptmobile.data.voice

/** Same word-neighbour rules as the enhanced voice's training frontend. */
internal object PortugueseSpeechV2Context {
    private val TER = "tem temos tendes tendo tenha tenham tenhamos tenhas tenho tens ter terei teremos teria teriam terias terá terás terão teríamos teve tido tinha tinham tinhas tive tivemos tiver tiveram tiverem tiveres tivermos tiveste têm tínhamos".split(' ').toSet()
    private val MATAR = "mata matam matamos matar mataram matas matava matavam mate matei matem matou".split(' ').toSet()
    private val SEDE_ABRE_DEPOIS = "actual administrativa antiga atual central da das distrital do dos episcopal europeia nacional nova oficial principal própria regional social".split(' ').toSet()
    private val SEDE_FORTE = "administrativa central distrital episcopal europeia nacional oficial principal regional social".split(' ').toSet()
    private val SEDE_ABRE_ANTES = "antiga cuja na nova numa pela à".split(' ').toSet()
    private val SEDE_INSTITUICAO = "associação banco bispado campanha clube comarca companhia concelho cooperativa câmara diocese distrito empresa federação freguesia governo junta misericórdia ordem partido sindicato sociedade".split(' ').toSet()
    private val SECA_VERBO_ANTES = "ainda aquilo ela ele isso isto já nunca não quem se sempre também tudo você".split(' ').toSet()
    private val SECA_VERBO_DEPOIS = "ao aos depressa devagar logo num numa rapidamente sozinha sozinho à às".split(' ').toSet()
    private val SECA_NOME_ANTES = "a aquela da essa esta grande na nova numa outra pela uma".split(' ').toSet()
    private val COZINHA = "alcaparra alcaparras alho ameixa ameixas amendoim amendoins ananás anchova anchovas assado azeite açafrão caju camarão camarões caramelo caril carne carril cebola cereja cerejas cerveja chocolate churrasco coco cogumelo cogumelos curry escabeche estufado framboesa framboesas frango frutos gema gemas gengibre iogurte laranja leite limão malagueta malaguetas manga manteiga maracujá marisco mel morango morangos mostarda nata natas ostra ostras ovo ovos peixe pesto pimenta pimento pimentos porco queijo rábano soja tamarindo tomate vinagre vinho vitela wasabi".split(' ').toSet()
    private val MOLHAR = "molha molham molhas molhe molhem molhes".split(' ').toSet()
    private val MOLHO_VERBO_ANTES = "eu me não se te".split(' ').toSet()
    private val MOLHO_VERBO_DEPOIS = "a as bem nunca o os sempre".split(' ').toSet()
    private val DETERMINANTE = "a ao aos aquela aquelas aquele aqueles as cada da das do dois dos duas dum duma essa essas esse esses esta estas este estes meia meio meu meus minha minhas na nas no nos nossa nosso num numa o os outra outro pela pelas pelo pelos primeira qualquer quatro segunda seu seus sua suas teu teus três tua tuas um uma umas uns vossa vosso à às última".split(' ').toSet()
    private val A_INFINITIVO = "ajudar ajudou anda andam andava andavam aprender aprendeu começa começam começar começaram começou continua continuam continuar ensinar ensinou estamos estar estava estavam esteve estiveram estou está estão foi foram ia iam ir vai vamos voltaram voltou vão".split(' ').toSet()
    private val COLHER_DE = "arroz azeite açúcar café chá farinha iogurte leite madeira manteiga mel metal pau plástico prata sal sobremesa sopa xarope".split(' ').toSet()
    private val VERBO_1P_ANTES = "ainda eu geralmente hoje já mal normalmente nunca não quando raramente sempre só também".split(' ').toSet()
    private val GOSTO_NOME_ANTES = "a ao aos aquela aquelas aquele aqueles as bom cada com da dar das dava davam deu do dois dos duas dum duma dá dão essa essas esse esses esta estas este estes grande mau meia meio mesmo meu meus minha minhas muito na nas no nos nossa nosso num numa o os outra outro pela pelas pelo pelos pouco primeira qualquer quatro segunda sem seu seus sua suas tal tanto tem temos tendes tendo tenha tenham tenhamos tenhas tenho tens ter terei teremos teria teriam terias terá terás terão teríamos teu teus teve tido tinha tinham tinhas tive tivemos tiver tiveram tiverem tiveres tivermos tiveste três tua tuas têm tínhamos um uma umas uns vossa vosso à às última".split(' ').toSet()
    private val ACORDO_VERBO_DEPOIS = "cedo me muitas sempre tarde todas todos às".split(' ').toSet()
    private val PLURAL_ABERTO = "aeroportos ambiciosos ansiosos apetitosos argilosos carinhosos caroços cautelosos chuvosos compostos corvos cremosos criminosos criteriosos cuidadosos curiosos deliciosos desportos destroços dispostos dolorosos espaçosos estrondosos expostos famosos fornos fossos furiosos generosos grossos gulosos impostos interpostos jogos leprosos luminosos maliciosos maravilhosos medulosos misteriosos nebulosos numerosos opostos orgulhosos ossos paradoxos perigosos piedosos poderosos poros postos povos poços preciosos pressupostos propostos reforços religiosos respeitosos rigorosos saudosos silenciosos sobrepostos supostos talentosos terrosos troços valiosos vigorosos virtuosos volumosos".split(' ').toSet()
    private val OSO_NOMES = "barbosa esposa esposas esposos feitosa raposa raposas raposos".split(' ').toSet()
    private val OLA_FECHADA = "ampola ampolas autocontrole autocontroles boole cebola cebolas nicholas pole".split(' ').toSet()
    private val VERBO_SUJEITO = "ela elas ele eles eu lhe lhes me nos não nós que se te tu você vocês vos vós".split(' ').toSet()
    private val CLITICO_O = "a as la las lo los o os".split(' ').toSet()
    private val ANTES_CLITICO = "ainda já nunca não que quem se também".split(' ').toSet()
    private val NOME_ANTES = "a ao aos aquela aquelas aquele aqueles as bom cada com da das de do dois dos duas dum duma em essa essas esse esses esta estas este estes mais mau meia meio menos meu meus minha minhas muito na nas no nos nossa nosso num numa o os outra outro pela pelas pelo pelos pouco primeira qualquer quatro segunda sem seu seus sua suas tanto tem temos tendes tendo tenha tenham tenhamos tenhas tenho tens ter terei teremos teria teriam terias terá terás terão teríamos teu teus teve tido tinha tinham tinhas tive tivemos tiver tiveram tiverem tiveres tivermos tiveste três tua tuas têm tínhamos um uma umas uns vossa vosso à às última".split(' ').toSet()
    private val OBJECTO = "a as o os um uma umas uns".split(' ').toSet()
    private val A_NAO_OBJECTO = "gosto mais menos partir seguir".split(' ').toSet()
    private val CLITICO = "lhe lhes me nos se te vos".split(' ').toSet()
    private val LESTE_ANTES = "a ao banda costa de do europa extremo fronteira lado margem no nordeste norte o oeste para parte pelo sudeste sul vento ventos zona".split(' ').toSet()

    private val writtenStress = Regex("[áéíóúâêô]")
    private val adjective = Regex("[a-zà-ü]{2}os(a|as|os)$")
    private val openSuffix = Regex("ol(a|as|am|e|es|em)$")
    private val openVerbSuffix = Regex("(?:^|[ctm]|entre|sobre)olh(e|es|em)$")

    private fun word(words: List<String>, index: Int): String = words.getOrNull(index).orEmpty()

    private fun verbO(words: List<String>, index: Int, verbFollowers: Set<String> = emptySet()): Boolean {
        val before = word(words, index - 1)
        val before2 = word(words, index - 2)
        val after = word(words, index + 1)
        val after2 = word(words, index + 2)
        if (before in NOME_ANTES) return false
        if (before in MOLHO_VERBO_ANTES || before2 == "eu" || after in verbFollowers) return true
        return after in OBJECTO && !(after == "a" && (after2 in A_NAO_OBJECTO || after2.endsWith('r')))
    }

    private fun opensO(words: List<String>, index: Int): Boolean {
        val current = words[index]
        if (writtenStress.containsMatchIn(current)) return false
        if (current in PLURAL_ABERTO || (adjective.containsMatchIn(current) && current !in OSO_NOMES)) return true
        val before = word(words, index - 1)
        if (current in OLA_FECHADA || (current in setOf("rola", "rolas") && before in NOME_ANTES)) return false
        if (current in setOf("controle", "controles")) {
            return before in VERBO_SUJEITO || (before in CLITICO_O && word(words, index - 2) in ANTES_CLITICO)
        }
        if (openSuffix.containsMatchIn(current) || openVerbSuffix.containsMatchIn(current) || current in setOf("olhas", "olham")) return true
        return current == "olho" && verbO(words, index, setOf("para"))
    }

    /** Returns true only for the publisher's open-vowel decisions; other readings retain their lexical result. */
    fun opensVowel(words: List<String>, index: Int): Boolean {
        val current = words[index]
        val before = word(words, index - 1)
        val before2 = word(words, index - 2)
        val after = word(words, index + 1)
        val after2 = word(words, index + 2)
        if (current == "leste" && (before in LESTE_ANTES || after in setOf("do", "da", "dos", "das", "europeu", "europeia"))) return true
        when (current) {
            "sede", "sedes" -> {
                if (after in SEDE_FORTE) return true
                if (before in TER || before in setOf("com", "de", "muita", "pouca", "tanta") || (before == "a" && before2 in MATAR)) return false
                return after in SEDE_ABRE_DEPOIS || before in SEDE_ABRE_ANTES || (after == "de" && after2 in SEDE_INSTITUICAO)
            }
            "seca" -> {
                if (before in SECA_NOME_ANTES) return false
                return before in SECA_VERBO_ANTES ||
                    after in SECA_VERBO_DEPOIS ||
                    (before == "que" && index > 1 && after.isNotEmpty()) ||
                    after in setOf("o", "os", "a", "as", "tudo", "bem", "mal")
            }
            "colher", "colheres" -> {
                if (before == "a" && before2 in A_INFINITIVO) return false
                if (current == "colheres" && before !in setOf("se", "quando")) return true
                return before in DETERMINANTE || before in setOf("com", "sem") || (after == "de" && after2 in COLHER_DE)
            }
            "gosto" -> return before !in GOSTO_NOME_ANTES
            "almoço", "acordo" -> return before in VERBO_1P_ANTES || (current == "acordo" && after in ACORDO_VERBO_DEPOIS)
            "molho", "molhos" -> {
                if (current == "molho" && (verbO(words, index, CLITICO) || (index == 0 && after in MOLHO_VERBO_DEPOIS))) return true
                if (before == "de") return false
                return after == "de" && after2 !in COZINHA
            }
        }
        if (current in MOLHAR) return true
        return opensO(words, index)
    }
}
