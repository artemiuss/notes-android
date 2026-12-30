package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.Base
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Link
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.textHash
import java.time.Instant

/** The notes from the design mockups. */
object Samples {
    val NOW: Long = at("2026-12-29T14:18:30Z")
    private const val DAY = 24L * 60 * 60 * 1000

    fun at(time: String): Long = Instant.parse(time).toEpochMilli()

    const val SOUP = "soup"
    const val COPY = "packing-copy"
    const val COPY_NAME = "Packing list (conflict, Pixel 8, 2026-12-29 14-03).md"

    val SOUP_TEXT = """
        Serves 4, about 40 minutes.

        ## Ingredients

        - 250 g red lentils
        - 1 large onion
        - 2 carrots
        - 1 tbsp tomato paste
        - 1 tsp cumin
        - 1 litre of stock
        - **Lemon**, to serve

        ## Method

        1. Fry the onion and carrots until soft.
        2. Add the cumin and tomato paste. Stir for one minute.
        3. Add the lentils and the stock. Simmer for 25 minutes.
        4. Blend *half* of the soup to make it thicker.

        ## Next time

        - [x] Less salt
        - [ ] Try `smoked paprika`
    """.trimIndent()

    fun FakeServices.store(text: String): TextHash {
        val bytes = text.encodeToByteArray()
        return textHash(bytes).also { storage.texts[it] = bytes }
    }

    fun FakeServices.note(
        id: String,
        name: String,
        text: String,
        time: String,
        mark: Mark? = null,
        uploaded: Boolean = true,
    ): Note {
        val hash = store(text)
        val link = Link("file-$id", Base(name, if (uploaded) hash else store("$text (old)"), "1"))
        return Note(id, name, hash, at(time), link, mark = mark).also { storage.transaction { put(it) } }
    }

    fun FakeServices.saved(id: String, kind: Saved.Kind, name: String, text: String, days: Int, noteId: String = "gone-$id") =
        storage.transaction {
            val age = days * DAY
            put(Saved(id, kind, noteId, name, store(text), NOW - age, age))
        }

    fun FakeServices.connected() {
        connection.state.value = ConnectionState("anna@example.com", DriveFolder("folder-notes", "notes"))
        val time = at("2026-12-29T14:03:20Z")
        sync.status.value = SyncStatus(lastRunAt = time, lastSuccessAt = time, lastResult = SyncResult.Finished(0))
    }

    fun FakeServices.fill() {
        note(SOUP, "Lentil soup.md", SOUP_TEXT, "2026-12-29T14:18:00Z", uploaded = false)
        note(COPY, COPY_NAME, "Four days, one suitcase.\n\n- [ ] Passport\n- [ ] Swimwear\n- [ ] Sun cream", "2026-12-29T14:03:00Z", Mark.CONFLICT_PHONE)
        note("packing", "Packing list.md", "Three days, hand luggage only.\n\n- [ ] Passport\n- [ ] Rain jacket", "2026-12-29T13:47:00Z")
        note("books", "Book list.md", "To read next: a history of maps, a book about octopuses, short stories", "2026-12-28T11:26:00Z")
        note("windows", "Window measurements.txt", "Kitchen 120 x 90 cm, bedroom 140 x 120 cm, hall 60 x 90 cm", "2026-12-27T10:00:00Z", Mark.NOT_IN_DRIVE)
        note("sourdough", "Sourdough schedule.md", "Friday evening: feed the starter. Saturday 9:00: mix the dough", "2026-12-22T10:00:00Z")
        note("garden", "План огорода.md", "Помидоры у южной стены, за ними фасоль, зелень в горшках", "2025-12-15T10:00:00Z")
        saved("s1", Saved.Kind.REMOVED_IN_DRIVE, "Shopping list.md", "Milk, bread, apples", 1)
        saved("s2", Saved.Kind.DELETED_ON_PHONE, "Birthday menu.md", "Soup, pie, lemonade", 8)
        saved("s3", Saved.Kind.FOLDER_CHANGED, "Plant watering.txt", "Mondays and Thursdays", 13)
        saved("s4", Saved.Kind.PREVIOUS_VERSION, "Film list.md", "Comedies first", 27)
        saved("v1", Saved.Kind.PREVIOUS_VERSION, "Lentil soup.md", "Serves 2, about 40 minutes.", 0, SOUP)
        saved("v2", Saved.Kind.OVERWRITTEN, "Lentil soup.md", "Serves 6.", 5, SOUP)
        storage.transaction {
            log(Event(at("2026-12-29T14:03:20Z"), Event.Kind.UPLOADED, COPY_NAME))
            log(Event(at("2026-12-29T14:03:15Z"), Event.Kind.CONFLICT, "Packing list.md"))
            log(Event(at("2026-12-29T14:03:10Z"), Event.Kind.DOWNLOADED, "Book list.md"))
            log(Event(at("2026-12-28T18:40:00Z"), Event.Kind.NAME_REPLACED, "Garden plan.md", "Garden.md"))
            log(Event(at("2026-12-27T18:40:00Z"), Event.Kind.NOT_IN_DRIVE, "Window measurements.txt"))
        }
    }

    fun FakeServices.removals() {
        listOf("Recipes.md", "Bicycle repair.md", "Guest list.md", "Tent pegs.txt", "Songs.md").forEachIndexed { i, name ->
            note("removal-$i", name, "Text of $name", "2026-12-20T10:00:00Z", Mark.REMOVAL_ASKED)
        }
    }
}
