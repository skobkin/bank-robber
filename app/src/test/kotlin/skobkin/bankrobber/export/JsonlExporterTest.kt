package skobkin.bankrobber.export

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.ExtraInfo
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.RemovalReason
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.model.StyledMessage
import java.io.ByteArrayOutputStream

private const val CAPTURED_AT = 1_798_021_800_000L // 2026-12-23T10:30:00Z

private fun event(
    id: String = "id-1",
    type: EventType = EventType.POSTED,
    capturedAt: Long = CAPTURED_AT,
    packageName: String = "com.example.bank",
    text: NotificationText = NotificationText(),
) = CapturedEvent(
    id = id,
    type = type,
    capturedAt = capturedAt,
    timezoneId = "Europe/Belgrade",
    utcOffsetSeconds = 3600,
    packageName = packageName,
    appLabel = null,
    key = "0|com.example.bank|7|null|10001",
    notificationId = 7,
    tag = null,
    groupKey = null,
    group = null,
    isGroupSummary = false,
    channelId = null,
    flags = 0,
    category = null,
    postTime = capturedAt,
    notificationWhen = 0,
    removalReason = null,
    template = null,
    text = text,
    extras = emptyList(),
)

private fun stored(event: CapturedEvent = event(), seq: Long = 1, comment: String? = null) =
    StoredEvent(seq, event, comment)

private fun export(vararg events: StoredEvent): String {
    val output = ByteArrayOutputStream()
    JsonlExporter.write(events.toList(), output)
    return output.toByteArray().decodeToString(throwOnInvalidSequence = true)
}

private fun parse(line: String): JsonObject = Json.parseToJsonElement(line).jsonObject

private fun JsonElement?.string(): String? =
    if (this == JsonNull) null else this!!.jsonPrimitive.also { assertTrue(it.isString) }.content

/** Splits where Python's `str.splitlines()` would. */
private fun splitLikePython(text: String): List<String> {
    val breaks = "\n\r\u000B\u000C\u001C\u001D\u001E\u0085\u2028\u2029".toCharArray()
    return text.removeSuffix("\n").split(*breaks)
}

class JsonlExporterTest {
    private val nasty = listOf(
        "",
        "  leading and trailing  ",
        "\"quoted\" \\ back\\slash \\n not a newline /",
        (0..0x1F).map { it.toChar() }.joinToString("") + "\u007F",
        "line one\nline two\r\nline three\ttab",
        "1\u00A0234,56\u00A0€ ₽ \u202F\u200B",
        "family \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67",
        "cut emoji \uD83D",
        "\uDC68 orphan low",
        "swapped \uDC68\uD83D pair",
        "next\u0085line\u2028separator\u2029paragraph",
        "literal \\u2028 stays literal",
        "\uFEFFbom inside",
    )

    @Test
    fun everyStringSurvivesAndStaysOnOneLine() {
        val events = nasty.mapIndexed { i, s ->
            stored(
                event(
                    id = "id-$i",
                    text = NotificationText(
                        title = s,
                        text = s,
                        textLines = listOf(s, null, ""),
                        messages = listOf(StyledMessage(s, 5, s)),
                    ),
                ),
                seq = i.toLong(),
                comment = s,
            )
        }

        val output = export(*events.toTypedArray())

        assertTrue(output.endsWith("\n"))
        val lines = splitLikePython(output)
        assertEquals(nasty.size, lines.size)
        lines.zip(nasty).forEach { (line, expected) ->
            val record = parse(line)
            val text = record.getValue("text").jsonObject
            assertEquals(expected, text["title"].string())
            assertEquals(expected, text["text"].string())
            val textLines = text.getValue("textLines").jsonArray
            assertEquals(listOf(expected, null, ""), textLines.map { it.string() })
            val message = text.getValue("messages").jsonArray.single().jsonObject
            assertEquals(expected, message["text"].string())
            assertEquals(expected, message["sender"].string())
            assertEquals(expected, record["comment"].string())
        }
    }

    @Test
    fun nullsAndEmptyStringsAreDistinctAndKeysAlwaysPresent() {
        val record = parse(export(stored(event(text = NotificationText(title = "", textLines = emptyList())))).trimEnd())
        val text = record.getValue("text").jsonObject

        assertEquals("", text["title"].string())
        assertEquals(JsonNull, text["text"])
        assertEquals(JsonNull, text["messages"])
        assertEquals(JsonArray(emptyList()), text["textLines"])
        assertEquals(12, text.size)
        assertEquals(JsonNull, record["comment"])
        assertEquals(JsonNull, record["removalReason"])
        assertEquals("", parse(export(stored(comment = "")).trimEnd())["comment"].string())
    }

    @Test
    fun goldenLinePinsFieldNamesOrderAndFormats() {
        val full = event(
            type = EventType.REMOVED,
            capturedAt = CAPTURED_AT + 7,
            text = NotificationText(
                title = "Card *1234",
                titleBig = "Card",
                text = "-10.00 EUR",
                bigText = "-10.00 EUR at Example Shop",
                subText = "sub",
                summaryText = "summary",
                infoText = "info",
                textLines = listOf("a", null),
                tickerText = "ticker",
                conversationTitle = "chat",
                messages = listOf(StyledMessage("hi", 1_798_021_799_000, "Bank")),
                historicMessages = listOf(StyledMessage(null, null, null)),
            ),
        ).copy(
            appLabel = "Example Bank",
            tag = "tx-tag",
            groupKey = "0|com.example.bank|g:tx",
            group = "tx",
            isGroupSummary = true,
            channelId = "payments",
            flags = 16,
            category = "status",
            postTime = CAPTURED_AT,
            notificationWhen = CAPTURED_AT - 1_000,
            removalReason = RemovalReason(2, "CANCEL"),
            template = "android.app.Notification\$BigTextStyle",
            extras = listOf(ExtraInfo("android.title", "java.lang.String")),
        )

        val expected = """{"schemaVersion":1,"id":"id-1","type":"REMOVED","capturedAt":1798021800007,""" +
            """"capturedAtIso":"2026-12-23T11:30:00.007+01:00","timezoneId":"Europe/Belgrade","utcOffsetSeconds":3600,""" +
            """"packageName":"com.example.bank","appLabel":"Example Bank","key":"0|com.example.bank|7|null|10001",""" +
            """"notificationId":7,"tag":"tx-tag","groupKey":"0|com.example.bank|g:tx","group":"tx","isGroupSummary":true,""" +
            """"channelId":"payments","flags":16,"category":"status","postTime":1798021800000,""" +
            """"postTimeIso":"2026-12-23T11:30:00.000+01:00","notificationWhen":1798021799000,""" +
            """"notificationWhenIso":"2026-12-23T11:29:59.000+01:00","removalReason":{"code":2,"name":"CANCEL"},""" +
            """"template":"android.app.Notification${'$'}BigTextStyle","text":{"title":"Card *1234","titleBig":"Card",""" +
            """"text":"-10.00 EUR","bigText":"-10.00 EUR at Example Shop","subText":"sub","summaryText":"summary",""" +
            """"infoText":"info","textLines":["a",null],"tickerText":"ticker","conversationTitle":"chat",""" +
            """"messages":[{"text":"hi","timestamp":1798021799000,"sender":"Bank"}],""" +
            """"historicMessages":[{"text":null,"timestamp":null,"sender":null}]},""" +
            """"extras":[{"name":"android.title","type":"java.lang.String"}],"comment":"groceries"}""" + "\n"

        assertEquals(expected, export(stored(full, comment = "groceries")))
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun everyStoredFieldIsExported() {
        fun assertCovers(model: SerialDescriptor, exported: SerialDescriptor) {
            if (model.kind != StructureKind.CLASS && model.kind != StructureKind.LIST) return
            for (i in 0 until model.elementsCount) {
                val name = model.getElementName(i)
                val index = if (model.kind == StructureKind.LIST) i else exported.getElementIndex(name)
                assertTrue("$name is not exported", index >= 0)
                assertCovers(model.getElementDescriptor(i), exported.getElementDescriptor(index))
            }
        }

        assertCovers(CapturedEvent.serializer().descriptor, ExportRecord.serializer().descriptor)
    }

    @Test
    fun offsetsAndUnsetWhen() {
        fun record(offset: Int, notificationWhen: Long) = parse(
            export(stored(event().copy(utcOffsetSeconds = offset, notificationWhen = notificationWhen))).trimEnd(),
        )

        val utc = record(0, 0)
        assertEquals("2026-12-23T10:30:00.000+00:00", utc["capturedAtIso"].string())
        assertEquals(JsonNull, utc["notificationWhenIso"])
        assertEquals("0", utc.getValue("notificationWhen").jsonPrimitive.content)
        assertEquals("2026-12-23T07:00:00.000-03:30", record(-12_600, 0)["postTimeIso"].string())
    }

    @Test
    fun unformattableTimestampNullsOnlyItsIsoField() {
        // Far beyond year 9999 both ways, as an app may set `when`.
        for (bad in listOf(Long.MAX_VALUE, Long.MIN_VALUE, 300_000_000_000_000L)) {
            val record = parse(export(stored(event().copy(notificationWhen = bad))).trimEnd())

            assertEquals(JsonNull, record["notificationWhenIso"])
            assertEquals(bad.toString(), record.getValue("notificationWhen").jsonPrimitive.content)
            assertEquals("2026-12-23T11:30:00.000+01:00", record["capturedAtIso"].string())
            assertEquals("2026-12-23T11:30:00.000+01:00", record["postTimeIso"].string())
        }
    }

    @Test
    fun badOffsetNullsIsoFieldsWithoutAbortingTheExport() {
        val bad = event("bad").copy(utcOffsetSeconds = 100_000, notificationWhen = CAPTURED_AT)

        val lines = splitLikePython(export(stored(bad, seq = 1), stored(event("good"), seq = 2)))

        val record = parse(lines[0])
        listOf("capturedAtIso", "postTimeIso", "notificationWhenIso").forEach { assertEquals(JsonNull, record[it]) }
        assertEquals("100000", record.getValue("utcOffsetSeconds").jsonPrimitive.content)
        assertEquals(CAPTURED_AT.toString(), record.getValue("capturedAt").jsonPrimitive.content)
        assertEquals("2026-12-23T11:30:00.000+01:00", parse(lines[1])["capturedAtIso"].string())
    }

    @Test
    fun selectOrdersByCaptureTimeThenInsertion() {
        val events = listOf(
            stored(event("c", capturedAt = CAPTURED_AT + 1), seq = 1),
            stored(event("b", capturedAt = CAPTURED_AT), seq = 3),
            stored(event("a", capturedAt = CAPTURED_AT), seq = 2),
        )

        assertEquals(listOf("a", "b", "c"), JsonlExporter.select(events).map { it.event.id })
        assertEquals(listOf("a", "b", "c"), JsonlExporter.select(events.reversed()).map { it.event.id })
    }

    @Test
    fun selectFiltersByPackagesTypeAndExclusions() {
        val events = listOf(
            stored(event("1", packageName = "a", type = EventType.POSTED), seq = 1),
            stored(event("2", packageName = "a", type = EventType.REMOVED), seq = 2),
            stored(event("3", packageName = "b", type = EventType.POSTED), seq = 3),
            stored(event("4", packageName = "c", type = EventType.REMOVED), seq = 4),
        )
        fun ids(filter: EventFilter = EventFilter(), excluded: Set<String> = emptySet()) =
            JsonlExporter.select(events, filter, excluded).map { it.event.id }

        assertEquals(listOf("1", "2", "3", "4"), ids())
        assertEquals(listOf("1", "2", "3"), ids(EventFilter(packages = setOf("a", "b"))))
        assertEquals(listOf("2", "4"), ids(EventFilter(type = EventType.REMOVED)))
        assertEquals(listOf("2"), ids(EventFilter(setOf("a"), EventType.REMOVED)))
        assertEquals(listOf("1", "3"), ids(excluded = setOf("2", "4", "unknown")))
        assertEquals(emptyList<String>(), ids(EventFilter(setOf("c")), setOf("4")))
    }

    @Test
    fun identicalEventsAreAllExportedInOrder() {
        val events = listOf("x", "y", "z").mapIndexed { i, id -> stored(event(id), seq = i.toLong()) }

        val lines = splitLikePython(export(*JsonlExporter.select(events).toTypedArray()))

        assertEquals(listOf("x", "y", "z"), lines.map { parse(it)["id"].string() })
    }

    @Test
    fun emptyListWritesNothing() {
        assertEquals("", export())
        assertEquals(emptyList<StoredEvent>(), JsonlExporter.select(emptyList()))
    }

    @Test
    fun writeHasNoBomAndLeavesTheStreamOpen() {
        var closed = false
        val output = object : ByteArrayOutputStream() {
            override fun close() {
                closed = true
            }
        }

        JsonlExporter.write(listOf(stored()), output)

        assertEquals('{'.code.toByte(), output.toByteArray().first())
        assertFalse(closed)
    }
}
