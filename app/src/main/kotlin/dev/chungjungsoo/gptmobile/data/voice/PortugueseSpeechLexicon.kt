/*
 * Adapted from pronuncia-pt 0.2.0, Copyright 2026 José Rui, Apache-2.0.
 * Source commit 744e42406fd481fbe61f3b67bf8012a7d29cb57a.
 * Retains the complete exception and measured open-vowel lists for model compatibility.
 */
package dev.chungjungsoo.gptmobile.data.voice

internal object PortugueseSpeechLexicon {
    val exceptions = mapOf(
        "quero" to "k ˈɛ ɾ u",
        "quer" to "k ˈɛ ɾ",
        "o" to "u",
        "a" to "ɐ",
        "os" to "u S",
        "as" to "ɐ S",
        "e" to "i",
        "é" to "ˈɛ",
        "de" to "d ɨ",
        "do" to "d u",
        "da" to "d ɐ",
        "dos" to "d u S",
        "das" to "d ɐ S",
        "que" to "k ɨ",
        "se" to "s ɨ",
        "me" to "m ɨ",
        "te" to "t ɨ",
        "lhe" to "ʎ ɨ",
        "lhes" to "ʎ ɨ S",
        "nos" to "n u S",
        "vos" to "v u S",
        "no" to "n u",
        "na" to "n ɐ",
        "nas" to "n ɐ S",
        "ao" to "a w",
        "aos" to "a w S",
        "à" to "a",
        "às" to "a S",
        "em" to "ɐ̃ j",
        "com" to "k õ",
        "por" to "p u ɾ",
        "para" to "p ɐ ɾ ɐ",
        "pelo" to "p ɨ l u",
        "pela" to "p ɨ l ɐ",
        "pelos" to "p ɨ l u S",
        "pelas" to "p ɨ l ɐ S",
        "mas" to "m ɐ S",
        "nem" to "n ɐ̃ j",
        "sem" to "s ɐ̃ j",
        "um" to "ˈũ",
        "uns" to "ˈũ S",
        "num" to "n ũ",
        "numa" to "n ˈu m ɐ",
        "ou" to "ˈo",
        "lo" to "l u",
        "la" to "l ɐ",
        "los" to "l u S",
        "las" to "l ɐ S",
        "no-lo" to "n u l u",
        "muito" to "m ˈũ j t u",
        "muita" to "m ˈũ j t ɐ",
        "muitos" to "m ˈũ j t u S",
        "muitas" to "m ˈũ j t ɐ S",
        "ele" to "ˈe l ɨ",
        "eles" to "ˈe l ɨ S",
        "ela" to "ˈɛ l ɐ",
        "elas" to "ˈɛ l ɐ S",
        "este" to "ˈe ʃ t ɨ",
        "esta" to "ˈɛ ʃ t ɐ",
        "estes" to "ˈe ʃ t ɨ S",
        "estas" to "ˈɛ ʃ t ɐ S",
        "esse" to "ˈe s ɨ",
        "essa" to "ˈɛ s ɐ",
        "isto" to "ˈi ʃ t u",
        "isso" to "ˈi s u",
        "aquele" to "ɐ k ˈe l ɨ",
        "aquela" to "ɐ k ˈɛ l ɐ",
        "aquilo" to "ɐ k ˈi l u",
        "hoje" to "ˈo ʒ ɨ",
        "sete" to "s ˈɛ t ɨ",
        "nove" to "n ˈɔ v ɨ",
        "novo" to "n ˈo v u",
        "nova" to "n ˈɔ v ɐ",
        "novos" to "n ˈɔ v u S",
        "novas" to "n ˈɔ v ɐ S",
        "porta" to "p ˈɔ ɾ t ɐ",
        "pedra" to "p ˈɛ d ɾ ɐ",
        "festa" to "f ˈɛ ʃ t ɐ",
        "certo" to "s ˈɛ ɾ t u",
        "certa" to "s ˈɛ ɾ t ɐ",
        "terra" to "t ˈɛ ʁ ɐ",
        "guerra" to "ɡ ˈɛ ʁ ɐ",
        "velho" to "v ˈɐ ʎ u",
        "velha" to "v ˈɐ ʎ ɐ",
        "mesmo" to "m ˈe ʒ m u",
        "mesma" to "m ˈe ʒ m ɐ",
        "fora" to "f ˈɔ ɾ ɐ",
        "agora" to "ɐ ɡ ˈɔ ɾ ɐ",
        "hora" to "ˈɔ ɾ ɐ",
        "horas" to "ˈɔ ɾ ɐ S",
        "cedo" to "s ˈe d u",
        "perto" to "p ˈɛ ɾ t u",
        "pé" to "p ˈɛ",
        "café" to "k ɐ f ˈɛ",
        "sexta" to "s ˈɐ j ʃ t ɐ",
        "seis" to "s ˈɐ j S",
        "dez" to "d ˈɛ S",
        "três" to "t ɾ ˈe S",
        "dois" to "d ˈo j S",
        "doze" to "d ˈo z ɨ",
        "treze" to "t ɾ ˈe z ɨ",
        "dezasseis" to "d ɨ z ɐ s ˈɐ j S",
        "táxi" to "t ˈa k s i",
        "fixo" to "f ˈi k s u",
        "fixa" to "f ˈi k s ɐ",
        "sexo" to "s ˈɛ k s u",
        "complexo" to "k õ p l ˈɛ k s u",
        "reflexo" to "ʁ ɨ f l ˈɛ k s u",
        "fluxo" to "f l ˈu k s u",
        "tóxico" to "t ˈɔ k s i k u",
        "próximo" to "p ɾ ˈɔ s i m u",
        "próxima" to "p ɾ ˈɔ s i m ɐ",
        "máximo" to "m ˈa s i m u",
        "auxílio" to "a w s ˈi l j u",
        "trouxe" to "t ɾ ˈo s ɨ",
        "exame" to "i z ˈɐ m ɨ",
        "exemplo" to "i z ˈẽ p l u",
        "existe" to "i z ˈi ʃ t ɨ",
        "existir" to "i z i ʃ t ˈi ɾ",
        "êxito" to "ˈɐ j z i t u",
        "exacto" to "i z ˈa t u",
        "exacta" to "i z ˈa t ɐ",
        "nunca" to "n ˈũ k ɐ",
        "bom" to "b ˈõ",
        "boa" to "b ˈo ɐ",
        "boas" to "b ˈo ɐ S",
        "bons" to "b ˈõ S",
        "rio" to "ʁ ˈi u",
        "dia" to "d ˈi ɐ",
        "dias" to "d ˈi ɐ S",
        "tia" to "t ˈi ɐ",
        "tio" to "t ˈi u",
        "rua" to "ʁ ˈu ɐ",
        "lua" to "l ˈu ɐ",
        "sua" to "s ˈu ɐ",
        "suas" to "s ˈu ɐ S",
        "tua" to "t ˈu ɐ",
        "voo" to "v ˈo u",
        "coelho" to "k u ˈɐ ʎ u",
        "olho" to "ˈo ʎ u",
        "olhos" to "ˈɔ ʎ u S",
        "obra" to "ˈɔ b ɾ ɐ",
        "onde" to "ˈõ d ɨ",
        "homem" to "ˈɔ m ɐ̃ j",
        "homens" to "ˈɔ m ɐ̃ j S",
        "mulher" to "m u ʎ ˈɛ ɾ",
        "flor" to "f l ˈo ɾ",
        "flores" to "f l ˈo ɾ ɨ S",
        "melhor" to "m ɨ ʎ ˈɔ ɾ",
        "pior" to "p j ˈɔ ɾ",
        "maior" to "m ɐ j ˈɔ ɾ",
        "menor" to "m ɨ n ˈɔ ɾ",
        "sol" to "s ˈɔ l",
        "avó" to "ɐ v ˈɔ",
        "avô" to "ɐ v ˈo",
        "só" to "s ˈɔ",
        "nós" to "n ˈɔ S",
        "vós" to "v ˈɔ S",
        "sobre" to "s ˈo b ɾ ɨ",
        "depois" to "d ɨ p ˈo j S",
        "também" to "t ɐ̃ b ˈɐ̃ j",
        "porque" to "p u ɾ k ˈe",
        "porquê" to "p u ɾ k ˈe",
        "quando" to "k w ˈɐ̃ d u"
    )

    val openVowels: Set<String> = """
        aberta aberto abertos acessam acesso acessos acontece adega adoro afeta afetam ahmed albufera alegra
        alegre alegres alex alfabeto amarela amarelas amarelo amarelos amostra amostras anel anexo aparece
        aparecem aperta aprendera aquelas atletas atmosfera atravessa atravessam atravesse atreve banner
        bebe beisebol belo best biblioteca bibliotecas bicicleta bicicletas blogs bola boneca boneco borda
        bordas bordo botas breve bruxelas caderno canyamel capela capella caracteres caramelo carrega
        carregam castelo cautela cega cego cegos celebra certos cestas chefe chefes chora chove cisterna
        cluster coberta cobertas coberto cobertos cobra cobre cobrem cogumelo cogumelos colegas coleta
        começa começam completa completo completos composta comprometem concreto conforme congresso conhece
        conhecem consegue conseguem considera consideram considere controla conversa conversam conversas
        corda cordas corpos correm correta corretas correto corta corte costa costas cresce crescem daniel
        decreto del dela deliciosa depressa deram derrete desaparece descoberta descoberto deserto dessa
        dessas desta destas deve devem dezenove dezessete dialeto dietas direta direto dispersas dissera
        disseram diversas dorme droga drogas durou eiffel el elabora embora encostas enfurece enorme entrega
        entregue envelhecem era eram ergue erva escola escolas escreve esforços espanhol espanhola
        espanholas espera espere espero espertos essas estabelece estabelecem estiver estiverem estivesse
        estresse etc eterno eva ex excede excesso exceto explorer externas externos famosa ferro festas
        filhotes fizer fizeram fizerem flora floresce floresta florestas foge fogos forma formam formas
        fornece fornecem forneça fortalece forte fortes fotos futebol gabriel gaiola gaivota gera geram
        gesto gestos golpes gosta governa governam guilherme hacker honesta honesto hotel houver humor idosa
        idosos impede impedem importa incerto incompleta incorporam incorretas incorreto inferno inglaterra
        ingressos interna internas internet interno inverno invernos janela janelas jennifer joga jogam
        jogue jovem jovens keras kernel lanterna laptop laptops lebre leva levam leve leves lidera logs loja
        lojas maionese maiores manchetes manifesta manifesto manoel mantiveram maravilhosa marcelo maresme
        martelo meca mede mel melhora melhores menores merece merecem mestre mestres metas metros microsoft
        miguel modernos modo moeda moedas mora moram morta morte mortos mostra mostram mostre motocicleta
        motocicletas move movem mulheres naquela navega nela neles nessa nessas nesta nestas neto netos neve
        nobre noel noites normas norte nossas nosso nossos notas objeto objetos obras observa oeste oferece
        oferta olha olham olhe ora ordem ordens orquestra ovos pacotes paella painel palestra panela panelas
        panquecas pantera papel parece parecem pedem pedestres pedras pegam pele perca perde pere perigosa
        permanece permanecem perna pernas pesa pesca pesetas peça peças peço piores pixels plataforma pobre
        podem poeta porcos possam poça preciosa prefere preferem pressa prestes primavera processo processos
        progresso projeto projetos prometa proposta propostas prova provas puder puderam pudessem quaresma
        quebra quebram queda quedas querem quieto quiser quisermos quisesse rafael raquel recebe recebem
        recupera regras reserva resposta respostas resta restam resto retorna retornam retos revela reza
        rocha rochas roda rodas rosa saberem sangonera santander secas secretas segue seguem selva sequer
        serra serve servem short shorts snowboarder sobe soneca sorte sucesso super suporte tabela tabelas
        tablet tarefa tarefas taverna telas terno ternos terras testa teste testes teto tigela tijolos tiver
        tiveram tiverem tivermos tivesse tivessem torna tornam torta transporte trouxeram uniformes universo
        vanessa vela velas verme versa verso versos vestem vieram vilela volta voltas volte web york zero
        àquela
    """.trimIndent().split(Regex("\\s+")).toSet()
}
