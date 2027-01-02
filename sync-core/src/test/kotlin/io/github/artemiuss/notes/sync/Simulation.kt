package io.github.artemiuss.notes.sync

import kotlin.random.Random

/** What must always be true. The exact definitions are where each one is checked in [Simulation]. */
enum class Invariant {
    /** A text that a user saved, or that our upload overwrote, is nowhere to be found. */
    TEXT_LOST,

    /** The database refers to a text that is not stored. */
    TEXT_MISSING_IN_STORE,

    /** Sync took a text away from a visible note without leaving it anywhere on the phone. */
    REMOVED_WITHOUT_COPY,

    /** Sync removed a note although its file was neither trashed nor moved. */
    REMOVED_WITHOUT_EVIDENCE,

    /** The app changed a file that is not its business. */
    FOREIGN_FILE_CHANGED,

    /** The app did something with a note that the user was not asked about, or not what they have answered. */
    WITHOUT_CONSENT,

    /** A note does not say any more that there is another version, although the user has not looked at it. */
    MARK_LOST,

    /** The engine threw an exception instead of returning a result. */
    ENGINE_THREW,

    /** After everything has calmed down, runs still do not succeed. */
    RUN_FAILS,

    /** After everything has calmed down, each round still creates more notes. */
    ENDLESS_GROWTH,

    /** After everything has calmed down, runs still change something. */
    NEVER_QUIET,

    /** Sync has nothing left to do, but a phone and its Drive folder are not the same. */
    NOT_THE_SAME,
}

class Violation(val invariant: Invariant, message: String, cause: Throwable? = null) :
    AssertionError("$invariant: $message", cause)

/** Runs one [Scenario]: two phones, a computer and the web UI share one Drive. Throws [Violation]. */
class Simulation(
    private val scenario: Scenario,
    engine: (Notes, Drive) -> Syncer,
    /** Receives a readable line for everything that happens. */
    private val log: ((String) -> Unit)? = null,
) {
    private val drive = FakeDrive(Random(scenario.seed), scenario.setup.historyLimit)
    private val clock = Clock()
    private val folders = mutableListOf(drive.addFolder("notes"), drive.addFolder("other"))
    private val elsewhere = drive.addFolder("elsewhere")
    private val phones = scenario.setup.clockErrors.mapIndexed { index, error ->
        Phone(index, FakePhone("phone${index + 1}", drive, clock, error, engine))
    }

    /** Texts as `t7`, so that the log can be read. */
    private val labels = HashMap<TextHash, String>()
    private val allTexts = mutableListOf<String>()

    private class Copy(val name: String, val text: TextHash)
    private class Unfinished(val folderId: String, val name: String, val basedOn: TextHash)

    /** What the computer received last, by file ID. */
    private val computer = LinkedHashMap<String, Copy>()

    /** The files the computer has deleted and not created again yet. */
    private val unfinished = mutableListOf<Unfinished>()

    private var indent = ""

    /** The first violation. Kept because the engine may catch what a check inside it throws. */
    private var violation: Violation? = null

    private inner class Phone(val index: Int, val fake: FakePhone) {
        val name = fake.name

        /** The open editor continues in the note and from the version that the last save returned. */
        var editor: Note? = null
        var running = false

        /** The engine is working right now, and not a user who acts in the middle of a run. */
        var engineActs = false
        var lastResult: SyncResult? = null
        var runStarted = 0
        var keepsOthers = false
        var trackedAtStart = emptySet<String>()

        /** Notes that the user deleted only from the phone, because their files were not in Drive. */
        val onlyFromPhone = HashSet<String>()

        /** The entries in the app trash before the folder was changed. */
        var savedBefore = emptySet<String>()

        /** Which texts the user of this phone started from when saving a text. */
        val origins = HashMap<TextHash, MutableSet<TextHash>>()

        val folderId get() = fake.stored.folderId
        val tracked: Set<String>
            get() = fake.stored.notes.values.flatMapTo(HashSet()) { note ->
                listOfNotNull(note.link?.fileId, (note.pending as? Pending.Create)?.fileId)
            }
    }

    init {
        drive.onOverwrite = { client, item, replaced, sent -> overwritten(phone(client), item, replaced, sent) }
        drive.onRevisionLost = { item, revision -> revisionLost(item, revision) }
        drive.onWrite = { client, request, folderId, item -> checkWrite(phone(client), request, folderId, item) }
        phones.forEach { phone ->
            phone.fake.setUp { it.copy(folderId = folders[0]) }
            phone.fake.onCommit = { before, after -> checkCommit(phone, before, after) }
        }
    }

    private fun phone(client: FakeDrive.Client) = phones.single { it.fake.client === client }

    fun run() {
        val random = Random(scenario.seed)
        repeat(scenario.setup.files) {
            val name = NAMES.random(random)
            val text = newText(random)
            val id = drive.addFile(folders[0], name, text)
            log { "Drive has $id '$name' with ${label(textHash(text.encodeToByteArray()))}" }
        }
        scenario.steps.forEachIndexed { number, step ->
            indent = "${number + 1}. "
            perform(step)
            checkPhoneTexts()
        }
        settle()
    }

    // --- nothing is lost -------------------------------------------------------------------------------------------

    /** Texts that must exist somewhere, with the reason. */
    private val required = LinkedHashMap<TextHash, String>()

    /** When someone last saved a text that they had started from this one. */
    private val continuedAt = HashMap<TextHash, Int>()

    /** A text of somebody else that an upload replaced, until it is on a phone. */
    private class Overwritten(val by: Phone, val fileId: String, val revision: FakeDrive.Revision)

    private val overwritten = mutableListOf<Overwritten>()

    /** A person saved something they had started from [basedOn], so that text has done its duty. */
    private fun continued(basedOn: TextHash) {
        required.remove(basedOn)
        continuedAt[basedOn] = drive.nextTick()
    }

    private fun savedOnPhone(phone: Phone, text: TextHash, basedOn: TextHash?) {
        if (text == basedOn) return
        if (basedOn != null) {
            continued(basedOn)
            phone.origins.getOrPut(text) { mutableSetOf() } += basedOn
        }
        required[text] = "saved on ${phone.name}"
    }

    /**
     * Our upload replaced a text. That is all right only if the user of this phone started from it. Going back from the
     * uploaded text, the search ends at the version on which phone and Drive last agreed: whoever restored an even older
     * text in Drive did so without this user knowing.
     */
    private fun overwritten(phone: Phone, item: FakeDrive.Item, replaced: FakeDrive.Revision, sent: TextHash) {
        val base = phone.fake.stored.notes.values.firstOrNull { it.link?.fileId == item.id }?.link?.base?.text
        val known = mutableSetOf(sent)
        var next = setOf(sent)
        while (next.isNotEmpty()) {
            next = next.filter { it == sent || it != base }.flatMap { phone.origins[it].orEmpty() }.toSet() - known
            known += next
        }
        if (replaced.text !in known) {
            log { "    (overwrites ${label(replaced.text)} by ${replaced.author}, unknown to the user)" }
            overwritten += Overwritten(phone, item.id, replaced)
        }
    }

    /** The only excuse: Drive lost the overwritten text before the app could save it on a phone. */
    private val accessSince = HashMap<String, Int>()

    /** Gives the phones access to the file again. */
    private fun giveAccessBack(fileId: String) {
        accessSince[fileId] = drive.nextTick()
        drive.withoutAccess -= fileId
    }

    private fun revisionLost(item: FakeDrive.Item, revision: FakeDrive.Revision) {
        noticeSaved()
        if (overwritten.removeAll { it.revision === revision }) {
            log { "    (Drive lost ${label(revision.text)} of ${item.id} before it was saved: excused)" }
        }
    }

    /** From the moment an overwritten text is on a phone, it is like any other text there. */
    private fun noticeSaved() {
        overwritten.removeAll { entry ->
            val text = entry.revision.text
            val continued = (continuedAt[text] ?: 0) > entry.revision.savedAt
            val onPhone = phones.any { it.fake.holds(text) }
            if (onPhone && !continued) required.putIfAbsent(text, "by ${entry.revision.author}, overwritten by ${entry.by.name}")
            onPhone || continued
        }
    }

    private fun exists(text: TextHash) =
        phones.any { it.fake.holds(text) } || drive.all().any { it.head?.text == text }

    /** Holds at every moment, also between two transactions of a run. */
    private fun checkPhoneTexts() {
        for ((text, reason) in required) {
            if (!exists(text)) fail(Invariant.TEXT_LOST, "${label(text)}, $reason, is not in any note, saved entry or file")
        }
    }

    /**
     * Checked only when the app had its chance: it needs further requests to save a text that [phone] overwrote. An
     * equal text in another file is enough, and what people do to that file later is their own affair.
     */
    private fun checkOverwritten(phone: Phone, whenChecked: String) {
        noticeSaved()
        overwritten.removeAll { it.by === phone && exists(it.revision.text) }
        // Without access to the file, the app can only remember that it has to look. It does so in the first run that begins later.
        val entry = overwritten.firstOrNull {
            it.by === phone && it.fileId !in drive.withoutAccess && (accessSince[it.fileId] ?: 0) <= phone.runStarted
        } ?: return
        val what = "${label(entry.revision.text)} by ${entry.revision.author}, overwritten in ${entry.fileId}"
        fail(Invariant.TEXT_LOST, "$what by ${phone.name}, was not saved $whenChecked")
    }

    // --- checks while the engine works -----------------------------------------------------------------------------

    private fun fail(invariant: Invariant, message: String, cause: Throwable? = null): Nothing {
        val first = violation ?: Violation(invariant, message, cause).also { violation = it }
        throw first
    }

    private fun checkCommit(phone: Phone, before: Stored, after: Stored) {
        val texts = after.notes.values.map { it.text } + after.saved.values.map { it.text }
        texts.firstOrNull { it !in phone.fake.files }?.let {
            fail(Invariant.TEXT_MISSING_IN_STORE, "${phone.name} refers to ${label(it)}, which is not stored")
        }
        if (!phone.engineActs) return
        logCommit(phone, before, after)
        checkPhoneTexts()
        checkMarks(phone, before.visible, after)
        for (old in before.visible) {
            val new = after.notes[old.id]?.takeIf { !it.deleted }
            if (new?.text != old.text && !phone.fake.holds(old.text)) {
                fail(Invariant.REMOVED_WITHOUT_COPY, "${label(old.text)} of '${old.name}' is no longer on ${phone.name}")
            }
        }
        (after.saved - before.saved.keys).values.forEach { checkRemoval(phone, before.notes[it.noteId], it) }
    }

    /**
     * A removed note needs a reason that was true at some moment of this run. A removal the user agreed to is not
     * checked, because that reason may be older.
     */
    private fun checkRemoval(phone: Phone, note: Note?, saved: Saved) {
        val fileId = note?.link?.fileId
        val item = fileId?.let { drive.itemEver(it) }
        when (saved.kind) {
            Saved.Kind.REMOVED_IN_DRIVE ->
                if (note?.mark != Mark.REMOVAL_APPROVED &&
                    item?.wasRemovedFrom(phone.folderId, phone.runStarted) != true
                ) {
                    fail(Invariant.REMOVED_WITHOUT_EVIDENCE, "'${saved.name}' left ${phone.name}, but $fileId was not removed")
                }
            Saved.Kind.FOLDER_CHANGED ->
                if (phone.keepsOthers && saved.text !in item?.allTexts.orEmpty()) {
                    fail(Invariant.REMOVED_WITHOUT_EVIDENCE, "'${saved.name}' left ${phone.name}, but its text is not in Drive")
                }
            Saved.Kind.DELETED_ON_PHONE, Saved.Kind.PREVIOUS_VERSION, Saved.Kind.OVERWRITTEN, Saved.Kind.DISCARDED -> {}
        }
    }

    private fun checkWrite(phone: Phone, request: Request, folderId: String?, item: FakeDrive.Item?) {
        if (request.op == Op.CREATE) {
            if (folderId != phone.folderId) fail(Invariant.FOREIGN_FILE_CHANGED, "$request in $folderId, not in the selected folder")
            return
        }
        if (request.op == Op.TRASH && phone.fake.stored.notes.values.any { it.link?.fileId == item?.id && it.id in phone.onlyFromPhone }) {
            fail(Invariant.WITHOUT_CONSENT, "$request: '${item?.name}' was only to be deleted from ${phone.name}")
        }
        if (item == null || item.id in phone.trackedAtStart || item.id in phone.tracked) return
        if (item.parent != phone.folderId || item.head == null || !isNoteName(item.name)) {
            fail(Invariant.FOREIGN_FILE_CHANGED, "$request: '${item.name}' in ${item.parent} is not a note of ${phone.name}")
        }
    }

    // --- the steps -------------------------------------------------------------------------------------------------

    /** [focus] is the file the engine is about to use: that is where an action in the middle of a run hurts most. */
    private fun perform(step: Step, focus: String? = null) {
        when (step) {
            is Run -> run(step)
            is Act -> {
                val random = Random(step.seed)
                if (step.kind.onPhone) onPhone(phones[step.phone], step, random, focus)
                else outside(step.kind, random, focus)
            }
        }
    }

    private fun run(step: Run) {
        val phone = phones[step.phone]
        if (phone.running) return
        log { "${phone.name} starts ${step.task} with ${step.troubles.ifEmpty { "no troubles" }}" }
        val troubles = Troubles(phone, step)
        phone.running = true
        phone.engineActs = true
        phone.runStarted = drive.tick
        phone.trackedAtStart = phone.tracked
        val previousRandom = drive.random
        drive.random = Random(step.seed)
        try {
            when (step.task) {
                Task.SYNC -> {
                    val result = phone.fake.syncer.run(troubles::isCancelled)
                    phone.lastResult = result
                    log { "${phone.name}: $result" }
                    if (result == SyncResult.Finished(failed = 0) && !troubles.failed) {
                        checkOverwritten(phone, "although a later run succeeded")
                    }
                }
                Task.CHANGE_FOLDER -> changeFolder(phone, Random(step.seed), troubles)
            }
        } catch (e: Crash) {
            if (e.phone !== phone.fake) throw e
            log { "${phone.name}: the app was stopped" }
            restart(phone)
        } catch (e: NotImplementedError) {
            throw e
        } catch (e: Throwable) {
            throw violation ?: e as? Violation ?: Violation(Invariant.ENGINE_THREW, "${step.task} threw $e", e)
        } finally {
            troubles.end()
            drive.random = previousRandom
            phone.running = false
            phone.engineActs = false
        }
        violation?.let { throw it }
    }

    private fun changeFolder(phone: Phone, random: Random, troubles: Troubles) {
        val folderId = (folders.filter { drive.item(it) != null } - phone.folderId).ifEmpty { return }.random(random)
        val target = if (random.nextInt(6) == 0) null else folderId
        phone.keepsOthers = random.nextBoolean()
        phone.savedBefore = phone.fake.stored.saved.keys.toSet()
        var plan = try {
            phone.fake.syncer.planFolderChange()
        } catch (e: DriveException) {
            log { "${phone.name}: the folder was not changed: ${e.message}" }
            return
        }
        // The user reads the question, and meanwhile life goes on.
        troubles.moment(null)
        val folderBefore = phone.folderId
        val removals = { phone.fake.notes.saved().filter { it.kind == Saved.Kind.FOLDER_CHANGED }.map { it.id }.toSet() }
        val removalsBefore = removals()
        val givenUp = { phone.fake.stored.log.count { it.kind == Event.Kind.HISTORY_UNAVAILABLE } }
        val givenUpBefore = givenUp()
        try {
            // What was not in the plan is a new question. After a few of them, the user gives up.
            for (round in 1..4) {
                val known = phone.fake.stored.visible.map { it.id }.toSet()
                val next = phone.fake.syncer.changeFolder(plan, target, phone.keepsOthers)
                if (next == null) break
                if (phone.folderId != folderBefore) fail(Invariant.WITHOUT_CONSENT, "the folder was changed, and the user is asked again")
                log { "${phone.name}: ${known.size} notes, asked again" }
                if (round == 4) return
                plan = next
            }
            if (folderBefore != null && target != null) checkConsent(phone, plan)
        } catch (e: DriveException) {
            // Allowed while an unfinished upload cannot be checked, but then nothing may have been given up.
            if (phone.folderId != folderBefore || (removals() - removalsBefore).isNotEmpty()) {
                fail(Invariant.ENGINE_THREW, "the folder change was refused but had an effect", e)
            }
            log { "${phone.name}: the folder was not changed: ${e.message}" }
            return
        } finally {
            // With the folder, the app gives up the files that it cannot read now, and logs that. Also if it is stopped right after.
            if (phone.folderId != folderBefore && givenUp() > givenUpBefore) {
                overwritten.removeAll { it.by === phone && it.fileId in drive.withoutAccess }
            }
        }
        log { "${phone.name}: the folder is now $target, other notes ${if (phone.keepsOthers) "stay" else "are removed"}" }
    }

    /** Right after a change of the folder, before the next run creates the remaining notes in the new one. */
    private fun checkConsent(phone: Phone, plan: FolderChange) {
        val asked = plan.others.map { it.id }.toSet()
        val staying = phone.fake.stored.visible
        staying.firstOrNull { !phone.keepsOthers || it.id !in asked }?.let {
            fail(Invariant.WITHOUT_CONSENT, "'${it.name}' (${it.id}) of ${phone.name} would be uploaded to the new folder")
        }
        if (phone.keepsOthers) phone.fake.stored.saved.values.firstOrNull {
            it.kind == Saved.Kind.FOLDER_CHANGED && it.noteId in asked && it.id !in phone.savedBefore
        }?.let { fail(Invariant.WITHOUT_CONSENT, "'${it.name}' (${it.noteId}) should have stayed on ${phone.name}") }
    }

    private fun restart(phone: Phone) {
        phone.fake.restart()
        phone.editor = null
    }

    /** Makes the troubles of one run happen at their moments. */
    private inner class Troubles(private val phone: Phone, private val step: Run) {
        private val counts = HashMap<Op?, Int>()
        private var requests = 0
        private var checks = 0
        private var down: Fault? = null
        private var acting = false

        /** Did any request of this run fail because we made it fail? */
        var failed = false
            private set

        init {
            phone.fake.client.beforeRequest = { moment(it) }
            phone.fake.client.fault = ::fault
            phone.fake.beforeTransaction = { moment(null) }
            val stop = step.troubles.filterIsInstance<Crashed>().firstOrNull()?.stop
            phone.fake.stopAt(stop?.step, stop?.before == true)
        }

        fun end() {
            phone.fake.client.beforeRequest = {}
            phone.fake.client.fault = { null }
            phone.fake.beforeTransaction = {}
            phone.fake.stopAt(null)
        }

        fun isCancelled(): Boolean {
            checks++
            return step.troubles.any { it is Cancelled && checks > it.afterChecks }
        }

        fun moment(request: Request?) {
            if (acting) return
            val number = counts.merge(null, 1, Int::plus)!!
            val ofKind = request?.let { counts.merge(it.op, 1, Int::plus) }
            val now = step.troubles.filterIsInstance<Meanwhile>().filter {
                if (it.at.op == null) it.at.number == number else it.at.op == request?.op && it.at.number == ofKind
            }
            if (now.isEmpty()) return
            acting = true
            phone.engineActs = false
            val previousIndent = indent
            indent += "    meanwhile: "
            phone.fake.withoutStopping { now.forEach { perform(it.step, request?.fileId) } }
            indent = previousIndent
            phone.engineActs = true
            acting = false
        }

        private fun fault(request: Request): Fault? {
            requests++
            val failure = step.troubles.filterIsInstance<Failure>().firstOrNull {
                if (it.at.op == null) it.at.number == requests else it.at.op == request.op && it.at.number == counts[request.op]
            }
            var fault = down ?: failure?.fault
            // Only a request for one note can be refused for one note.
            val aboutOneNote = request.fileId != null && drive.item(request.fileId)?.isFolder != true
            if (fault == Fault.REFUSED && !aboutOneNote) fault = Fault.LOST_REQUEST
            if (failure?.lasting == true) down = fault
            if (fault != null) failed = true
            log { "    ${phone.name}: ${request.op} ${request.fileId.orEmpty()}${fault?.let { " -> $it" }.orEmpty()}" }
            return fault
        }
    }

    private fun onPhone(phone: Phone, act: Act, random: Random, focus: String?) {
        val fake = phone.fake
        val notes = fake.notes
        fun pick(notes: List<Note>): Note? =
            notes.firstOrNull { it.link?.fileId == focus && focus != null && random.nextInt(10) < 8 } ?: notes.randomOrNull(random)

        fun say(what: String) = log { "${phone.name}: $what" }

        /** Saves through [write] and remembers what the user expects to find again, also if the app stops meanwhile. */
        fun save(text: String, basedOn: TextHash?, write: (ByteArray) -> Note): Note {
            val bytes = text.encodeToByteArray()
            val before = fake.changes
            try {
                return write(bytes).also { savedOnPhone(phone, textHash(bytes), basedOn) }
            } catch (e: Crash) {
                if (fake.changes > before) savedOnPhone(phone, textHash(bytes), basedOn)
                throw e
            }
        }

        fun type(from: Note): Note {
            val text = newText(random)
            say("'${from.name}' (${from.id}) saved as ${label(textHash(text.encodeToByteArray()))}, started from ${label(from.text)}")
            return save(text, from.text) { notes.save(from.id, from.text, it, from.name) }
                .also { if (it.id != from.id) say("the text went to '${it.name}' (${it.id})") }
        }

        if (!phone.running) fake.stopAt(act.stop?.step, act.stop?.before == true)
        try {
            val visible = fake.stored.visible
            when (act.kind) {
                Kind.CREATE -> {
                    val text = newText(random)
                    val note = save(text, null) { notes.create(NAMES.random(random), it) }
                    say("created '${note.name}' (${note.id}) with ${label(note.text)}")
                }
                Kind.EDIT -> pick(visible)?.let { type(it) }
                Kind.OPEN_EDITOR -> pick(visible)?.let {
                    phone.editor = notes.open(it.id)!!.note
                    say("opened '${it.name}' (${it.id}) with ${label(it.text)}")
                }
                Kind.TYPE_IN_EDITOR -> phone.editor?.let { phone.editor = type(it) }
                Kind.CLOSE_EDITOR -> phone.editor = null
                Kind.RENAME -> pick(visible)?.let {
                    val renamed = notes.rename(it.id, NAMES.random(random))
                    say("renamed '${it.name}' (${it.id}) to '${renamed?.name}'")
                }
                Kind.DELETE -> pick(visible)?.let {
                    say("deletes '${it.name}' (${it.id})")
                    notes.delete(it.id)
                    if (it.mark != Mark.NOT_IN_DRIVE) phone.onlyFromPhone -= it.id   // it was restored and is now meant for Drive too
                }
                Kind.RESTORE -> fake.stored.saved.values.randomOrNull(random)?.let {
                    val note = notes.restore(it.id)
                    say("restored ${label(it.text)} (${it.kind}) as '${note?.name}' (${note?.id})")
                }
                Kind.ANSWER_QUESTION -> answer(phone, random, all = false)
                Kind.MARK_SEEN -> pick(visible.filter { it.mark != null })?.let { notes.markSeen(it.id) }
                Kind.CLEAN_UP -> notes.cleanUp()
                Kind.RESTART_APP -> {
                    say("restarts")
                    restart(phone)
                }
                else -> error("${act.kind} does not happen on a phone")
            }
        } catch (e: Crash) {
            say("the app was stopped during ${act.kind}")
            restart(phone)
        } finally {
            if (!phone.running) fake.stopAt(null)
        }
    }

    private fun answer(phone: Phone, random: Random, all: Boolean) {
        val notes = phone.fake.notes
        val visible = phone.fake.stored.visible
        val unavailable = visible.filter { it.mark == Mark.NOT_IN_DRIVE }
        for (note in if (all) unavailable else listOfNotNull(unavailable.randomOrNull(random))) {
            val upload = random.nextBoolean()
            log { "${phone.name}: '${note.name}' (${note.id}) is not in Drive: ${if (upload) "upload again" else "delete"}" }
            if (upload) {
                notes.uploadAgain(note.id)
            } else if (notes.deleteFromPhone(note.id, note.text) is Deletion.Done) phone.onlyFromPhone += note.id
        }
        if (visible.any { it.mark == Mark.REMOVAL_ASKED }) {
            val remove = random.nextBoolean()
            log { "${phone.name}: many notes disappeared: ${if (remove) "remove them" else "keep them"}" }
            notes.answerRemovals(notes.list().map { it.id }.toSet(), remove)
        }
        checkMarks(phone, visible, phone.fake.stored)
    }

    /** Only the user can settle that there is another version, by looking at it. */
    private fun checkMarks(phone: Phone, before: Collection<Note>, after: Stored) {
        fun Note.isMarked() = listOf(mark, unseen).any { it != null && !it.isAboutFile }
        before.firstOrNull { it.isMarked() && after.notes[it.id]?.run { deleted || isMarked() } == false }?.let {
            fail(Invariant.MARK_LOST, "'${it.name}' (${it.id}) on ${phone.name} does not say any more that there is another version")
        }
    }

    private fun outside(kind: Kind, random: Random, focus: String?) {
        fun pick(items: List<FakeDrive.Item>): FakeDrive.Item? =
            items.firstOrNull { it.id == focus && random.nextInt(10) < 8 } ?: items.randomOrNull(random)

        fun say(what: String) = log { what }
        val present = folders.filter { drive.item(it) != null }
        val inFolders = present.flatMap { drive.notesIn(it) }
        when (kind) {
            Kind.WEB_CREATE -> present.filter { !drive.isTrashed(drive.item(it)!!) }.randomOrNull(random)?.let { folder ->
                val name = (NAMES + ODD_NAMES).random(random)
                val text = newText(random)
                val id = drive.addFile(folder, name, text)
                say("web: created $id '$name' in $folder with ${label(drive.item(id)!!.head!!.text)}")
            }
            Kind.WEB_EDIT -> pick(inFolders)?.let { saveOutside(it, it.head!!.text, newText(random), "web") }
            Kind.WEB_RENAME -> pick(inFolders)?.let {
                val name = (NAMES + ODD_NAMES).random(random)
                say("web: renamed ${it.id} '${it.name}' to '$name'")
                drive.rename(it.id, name)
            }
            Kind.WEB_TRASH -> pick(inFolders)?.let {
                say("web: trashed ${it.id} '${it.name}'")
                drive.trash(it.id)
            }
            Kind.WEB_TRASH_MANY -> inFolders.shuffled(random).take(random.nextInt(4, 9)).forEach {
                say("web: trashed ${it.id} '${it.name}'")
                drive.trash(it.id)
            }
            Kind.WEB_UNTRASH -> pick(drive.all().filter { !it.isFolder && it.explicitlyTrashed })?.let {
                say("web: took ${it.id} '${it.name}' out of the trash")
                drive.untrash(it.id)
            }
            Kind.WEB_MOVE_OUT -> pick(inFolders)?.let {
                say("web: moved ${it.id} '${it.name}' out of the folder")
                drive.move(it.id, elsewhere)
            }
            Kind.WEB_MOVE_BACK -> pick(drive.notesIn(elsewhere))?.let { item ->
                present.randomOrNull(random)?.let { folder ->
                    say("web: moved ${item.id} '${item.name}' to $folder")
                    drive.move(item.id, folder)
                }
            }
            Kind.WEB_DELETE_PERMANENTLY -> pick(drive.all().filter { !it.isFolder })?.let {
                say("web: permanently deleted ${it.id} '${it.name}'")
                drive.deletePermanently(it.id)
            }
            Kind.WEB_TAKE_ACCESS -> pick(inFolders)?.let {
                say("web: the phones have no access to ${it.id} '${it.name}' any more")
                drive.withoutAccess += it.id
            }
            Kind.WEB_GIVE_ACCESS_BACK -> drive.withoutAccess.randomOrNull(random)?.let {
                say("web: the phones have access to $it again")
                giveAccessBack(it)
            }
            Kind.WEB_ADD_OTHER_FILE -> present.randomOrNull(random)?.let { folder ->
                when (random.nextInt(3)) {
                    0 -> drive.addFile(folder, "photo.png", "not a note")
                    1 -> drive.addGoogleDoc(folder, NAMES.random(random))
                    else -> drive.addFolder(NAMES.random(random), folder)
                }.let { say("web: added $it '${drive.item(it)!!.name}', which is not a note") }
            }
            Kind.WEB_TRASH_FOLDER -> present.randomOrNull(random)?.let {
                say("web: trashed the folder $it")
                drive.trash(it)
            }
            Kind.WEB_UNTRASH_FOLDER -> present.filter { drive.isTrashed(drive.item(it)!!) }.randomOrNull(random)?.let {
                say("web: took the folder $it out of the trash")
                drive.untrash(it)
            }
            // The second folder stays, so that there is always somewhere to go.
            Kind.WEB_DELETE_FOLDER -> if (present.size == folders.size && random.nextInt(3) == 0) {
                val folder = present.random(random)
                say("web: permanently deleted the folder $folder")
                drive.deletePermanently(folder)
            }
            Kind.COMPUTER_REFRESH -> {
                val share = if (random.nextBoolean()) 10 else 5
                computer.keys.removeAll { id -> inFolders.none { it.id == id } }
                inFolders.filter { random.nextInt(10) < share }.forEach { computer[it.id] = Copy(it.name, it.head!!.text) }
                say("computer: received ${computer.map { (id, copy) -> "$id ${label(copy.text)}" }}")
            }
            Kind.COMPUTER_SAVE -> pick(inFolders.filter { it.id in computer })?.let {
                val text = newText(random)
                saveOutside(it, computer.getValue(it.id).text, text, "computer")
                computer[it.id] = Copy(it.name, it.head!!.text)
            }
            Kind.COMPUTER_REPLACE -> pick(inFolders.filter { it.id in computer })?.let {
                deleteOnComputer(it)
                finishReplacing(random)
            }
            Kind.COMPUTER_REPLACE_SLOWLY ->
                if (unfinished.isNotEmpty()) finishReplacing(random)
                else pick(inFolders.filter { it.id in computer })?.let(::deleteOnComputer)
            Kind.DRIVE_PURGES_HISTORY -> pick(drive.all().filter { it.revisions.size > 1 })?.let {
                say("Drive purges the history of ${it.id}")
                drive.purgeHistory(it.id)
            }
            Kind.DRIVE_BREAKS_HISTORY -> pick(drive.all().filter { it.revisions.size > 1 })?.let {
                say("Drive no longer gives out old revisions of ${it.id}")
                drive.makeOldRevisionsUnreadable(it.id)
            }
            // Far less than 30 days in one scenario, so that the 30-day limit of the app trash is never an excuse.
            Kind.TIME_PASSES -> clock.advance(random.nextLong(3 * HOUR))
            else -> error("$kind happens on a phone")
        }
    }

    private fun saveOutside(item: FakeDrive.Item, basedOn: TextHash, text: String, by: String) {
        continued(basedOn)
        val replaced = label(item.head!!.text)
        drive.save(item.id, text, by)
        val saved = label(item.head!!.text)
        log { "$by: saved ${item.id} '${item.name}' as $saved, started from ${label(basedOn)}, over $replaced" }
    }

    private fun deleteOnComputer(item: FakeDrive.Item) {
        log { "computer: deleted ${item.id} '${item.name}', to create it again" }
        unfinished += Unfinished(item.parent, item.name, computer.remove(item.id)!!.text)
        drive.trash(item.id)
    }

    private fun finishReplacing(random: Random) {
        for (file in unfinished) {
            if (drive.item(file.folderId) == null) continue
            continued(file.basedOn)
            val id = drive.addFile(file.folderId, file.name, newText(random), "computer")
            val text = drive.item(id)!!.head!!.text
            computer[id] = Copy(file.name, text)
            log { "computer: created $id '${file.name}' with ${label(text)}, started from ${label(file.basedOn)}" }
        }
        unfinished.clear()
    }

    /** Mostly a new text. Sometimes one that was already used, or an empty one, because equal texts are a trap too. */
    private fun newText(random: Random): String {
        val text = when (random.nextInt(20)) {
            0, 1 -> allTexts.randomOrNull(random)
            2 -> ""
            else -> null
        } ?: "text ${allTexts.size + 1}\n"
        val hash = textHash(text.encodeToByteArray())
        if (hash !in labels) {
            allTexts += text
            labels[hash] = if (text.isEmpty()) "empty" else "t${allTexts.size}"
        }
        return text
    }

    // --- everything calms down -------------------------------------------------------------------------------------

    /**
     * Users stop, failures stop, and all questions get an answer. How many rounds may it take? A change goes to Drive in
     * one round and reaches the other phone in that round or the next. The longest chain is: a conflict on one phone,
     * its copy meeting a change on the other phone, a question about removed notes, its answer, and the result of the
     * answer reaching the first phone. That is five steps; [MAX_ROUNDS] leaves some room and does not depend on what an
     * engine happens to need.
     */
    private fun settle() {
        indent = "end: "
        val random = Random(scenario.seed)
        finishReplacing(random)
        drive.withoutAccess.toList().forEach(::giveAccessBack)
        folders.forEach { id -> drive.item(id)?.takeIf { drive.isTrashed(it) }?.let { drive.untrash(id) } }
        for (phone in phones) {
            phone.editor = null
            if (phone.folderId?.let { drive.item(it) } != null) continue
            val target = folders.first { drive.item(it) != null }
            phone.runStarted = drive.tick
            phone.keepsOthers = true
            phone.engineActs = true
            try {
                // An unreadable old version makes the engine refuse a few times before it gives that version up.
                repeat(MAX_ROUNDS) {
                    if (phone.folderId == target) return@repeat
                    try {
                        phone.fake.syncer.changeFolder(phone.fake.syncer.planFolderChange(), target, keepOthers = true)
                    } catch (e: DriveException) {
                        log { "${phone.name}: the folder was not changed: ${e.message}" }
                    }
                }
                if (phone.folderId != target) fail(Invariant.RUN_FAILS, "${phone.name} can never change its folder")
            } catch (e: NotImplementedError) {
                throw e
            } catch (e: Exception) {
                fail(Invariant.ENGINE_THREW, "changing the folder threw $e", e)
            }
            phone.engineActs = false
            log { "${phone.name}: the folder is now $target" }
        }
        val noteCounts = mutableListOf(noteCount())
        while (!isQuiet { round(random) }) {
            noteCounts += noteCount()
            if (noteCounts.size > MAX_ROUNDS) {
                val growing = noteCounts.takeLast(4).zipWithNext().all { (earlier, later) -> later > earlier }
                fail(
                    if (growing) Invariant.ENDLESS_GROWTH else Invariant.NEVER_QUIET,
                    "after $MAX_ROUNDS rounds sync still changes something; numbers of notes: $noteCounts",
                )
            }
        }
        phones.forEach(::checkSame)
        phones.forEach { checkOverwritten(it, "by the end") }
        repeat(2) {
            if (!isQuiet { round(random) }) fail(Invariant.NEVER_QUIET, "a run after a run without changes changed something")
        }
    }

    private fun round(random: Random) {
        for (phone in phones) {
            run(Run(Task.SYNC, random.nextInt(), phone.index))
            answer(phone, random, all = true)
            checkPhoneTexts()
        }
    }

    private fun noteCount() = phones.sumOf { it.fake.stored.visible.size }

    /** Did [action] neither send a write to Drive nor change a database? */
    private fun isQuiet(action: () -> Unit): Boolean {
        val before = phones.map { it.fake.client.writes to it.fake.changes }
        action()
        return before == phones.map { it.fake.client.writes to it.fake.changes }
    }

    /** The same files with the same names and texts, and a run that says so. */
    private fun checkSame(phone: Phone) {
        val inDrive = drive.notesIn(phone.folderId!!).associate { it.id to "'${it.name}' ${label(it.head!!.text)}" }
        val unlinked = mutableListOf<String>()
        val onPhone = mutableMapOf<String, String>()
        for (note in phone.fake.stored.visible) {
            val description = "'${note.name}' ${label(note.text)}"
            val fileId = note.link?.fileId
            if (fileId == null || onPhone.put(fileId, description) != null) unlinked += description
        }
        if (onPhone != inDrive || unlinked.isNotEmpty()) {
            val onlyPhone = onPhone.filter { inDrive[it.key] != it.value }
            val onlyDrive = inDrive.filter { onPhone[it.key] != it.value }
            fail(
                Invariant.NOT_THE_SAME,
                "only on ${phone.name}: $onlyPhone, without a file of their own: $unlinked, only in Drive: $onlyDrive",
            )
        }
        val result = phone.lastResult
        // A text of this phone's file that Drive refuses to give out may be reported as a failure while it is there.
        val excused = phone.tracked.any { id -> drive.item(id)?.revisions.orEmpty().any { it.unreadable } }
        if (result != SyncResult.Finished(failed = 0) && !(excused && result is SyncResult.Finished)) {
            fail(Invariant.RUN_FAILS, "${phone.name} has nothing left to do, but the result was $result")
        }
    }

    // --- the log ---------------------------------------------------------------------------------------------------

    private fun label(text: TextHash) = labels[text] ?: text

    private inline fun log(line: () -> String) {
        log?.invoke(indent + line())
    }

    private fun logCommit(phone: Phone, before: Stored, after: Stored) {
        if (log == null) return
        fun describe(note: Note) = "${note.id} '${note.name}' ${label(note.text)}" +
            listOfNotNull(
                "deleted".takeIf { note.deleted },
                note.mark?.name,
                note.unseen?.let { "then $it" },
                note.link?.let { "${it.fileId} '${it.base.name}' ${label(it.base.text)}" },
                note.pending?.let { it::class.simpleName },
            ).joinToString(prefix = " [", postfix = "]")
        val changed = after.notes.values.filter { before.notes[it.id] != it }.map(::describe) +
            (before.notes.keys - after.notes.keys).map { "$it is gone" } +
            (after.saved - before.saved.keys).values.map { "saved ${it.kind} '${it.name}' ${label(it.text)}" } +
            after.log.drop(before.log.size).map { "event ${it.kind} ${it.noteName.orEmpty()}" }
        changed.forEach { log { "    ${phone.name} stores: $it" } }
    }

    private companion object {
        const val MAX_ROUNDS = 8

        /** Few names, so that equal ones are frequent. */
        val NAMES = listOf("a.md", "A.md", "b.txt", "list.md", "plan.md")

        /** Names that the app would not give a note, but that Drive allows. */
        val ODD_NAMES = listOf("a:b.md", " plan.md", "list..md", "a (2).md", ".md")
    }
}
