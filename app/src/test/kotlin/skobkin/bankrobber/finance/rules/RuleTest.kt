package skobkin.bankrobber.finance.rules

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.model.LosslessJson

class RuleTest {
    /** A stored payload of version 0.4.0. It has to keep decoding: never edit, only add samples. */
    private val frozenPurchase = """
        {"id":"60000000-0000-0000-0000-000000000001","version":1,"name":"Kaspi purchase",
        "institutionId":"10000000-0000-0000-0000-000000000001","packageName":"example.wallet.kz",
        "enabled":true,"purpose":"OPERATION",
        "all":[{"fields":["TITLE"],"test":"EQUALS","texts":["Kaspi Gold"]},
               {"fields":["TEXT","BIG_TEXT","TEXT_LINES"],"test":"CONTAINS","texts":["Покупка:"]}],
        "reads":[{"fields":["TEXT","BIG_TEXT","TEXT_LINES"],"options":[
            {"pattern":{"template":"Покупка: {original} ({booked})"},
             "onlyBookedIn":"20000000-0000-0000-0000-000000000001","settlement":"PENDING"},
            {"pattern":{"template":"Покупка: {booked}"},"onlyBookedIn":"20000000-0000-0000-0000-000000000001"},
            {"pattern":{"template":"Покупка: {original}"}}]},
          {"fields":["TEXT","BIG_TEXT","TEXT_LINES"],"options":[{"pattern":{"template":"Покупка: {any}\n{merchant}"}}]}],
        "ignoredLines":["Доступно:"],
        "values":{"type":"EXPENSE","account":"30000000-0000-0000-0000-000000000001"},
        "numbers":"ASK",
        "currencyTokens":{"₸":"20000000-0000-0000-0000-000000000001","$":"20000000-0000-0000-0000-000000000002"}}
    """.trimIndent()

    private val frozenTransfer = """
        {"id":"60000000-0000-0000-0000-000000000002","version":1,"name":"Transfer between my accounts",
        "institutionId":"10000000-0000-0000-0000-000000000002","packageName":"example.bank.ru",
        "enabled":true,"purpose":"OPERATION",
        "all":[{"fields":["TEXT","BIG_TEXT","TEXT_LINES"],"test":"STARTS_WITH","texts":["Перевод между счетами"]}],
        "reads":[{"fields":["TEXT","BIG_TEXT","TEXT_LINES"],"options":[
            {"pattern":{"template":"Перевод между счетами на {toAccount} {received}"}}]}],
        "values":{"type":"TRANSFER"},"sameAmountOnBothSides":true,
        "defaults":[{"role":"PRIMARY","accountId":"30000000-0000-0000-0000-000000000002",
                     "onlyIfDestination":"30000000-0000-0000-0000-000000000003"}],
        "numbers":"ASK","currencyTokens":{"₽":"20000000-0000-0000-0000-000000000003"}}
    """.trimIndent()

    private fun decode(json: String) = LosslessJson.decode(Rule.serializer(), json)

    private fun encode(rule: Rule) = LosslessJson.encode(Rule.serializer(), rule)

    @Test
    fun theExamplesOfThePlanKeepDecoding() {
        assertEquals(purchase, decode(frozenPurchase))
        assertEquals(transfer, decode(frozenTransfer))
        assertEquals(purchase, decode(encode(purchase)))
        assertEquals(transfer, decode(encode(transfer)))
    }

    @Test
    fun aPatternIsWrittenWithOnlyTheKindItIs() {
        assertEquals(
            """{"template":"a"}""",
            LosslessJson.encode(Pattern.serializer(), Pattern(template = "a")),
        )
        assertEquals("""{"regex":"a"}""", LosslessJson.encode(Pattern.serializer(), Pattern(regex = "a")))
        for (json in listOf("{}", """{"template":"a","regex":"a"}""")) {
            assertThrows(IllegalArgumentException::class.java) { LosslessJson.decode(Pattern.serializer(), json) }
        }
    }

    @Test
    fun everyOptionalPartCanBeLeftOut() {
        val short = """
            {"id":"60000000-0000-0000-0000-000000000001","name":"Purchase",
            "institutionId":"10000000-0000-0000-0000-000000000001","packageName":"com.example.bank",
            "purpose":"EXCLUSION"}
        """
        val expected = Rule(purchase.id, 1, "Purchase", purchase.institutionId, "com.example.bank", true, Purpose.EXCLUSION)
        assertEquals(expected, decode(short))
    }

    @Test
    fun anUnknownEnumValueFails() {
        for ((known, unknown) in listOf(
            "\"OPERATION\"" to "\"GUESS\"",
            "\"EQUALS\"" to "\"ENDS_WITH\"",
            "\"TITLE\"" to "\"TICKER\"",
            "\"ASK\"" to "\"GUESS\"",
        )) {
            val changed = frozenPurchase.replace(known, unknown)
            assertThrows(unknown, SerializationException::class.java) { decode(changed) }
        }
    }

    @Test
    fun textFormsHideNamesTextsAndPatterns() {
        val label = LookupRef("test-source-a", LookupKind.LABEL, "team-a", "l01", "Travel")
        val rule = purchase.copy(values = purchase.values.copy(description = "Groceries", labels = listOf(label)))
        val shown = listOf(
            rule, rule.all, rule.reads, rule.reads[0].options, rule.reads[0].options[0].pattern, rule.values,
            transfer.defaults,
        ).joinToString()
        for (secret in listOf("Kaspi", "wallet", "Покупка", "Groceries", "Travel", "Доступно", "₸")) {
            assertFalse(secret, shown.contains(secret))
        }
        assertTrue(shown.contains(rule.id.value))
    }
}
