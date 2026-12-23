package com.vibe.retralauncher

import android.Manifest
import android.app.AlertDialog
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** The phone's address book as Sync needs it. Slow with many contacts: never on the main thread. */
class PhoneBook(private val resolver: ContentResolver) {
    /** Account ("type|name", "|" for the phone itself) of every raw contact still on the phone. */
    var accounts: Map<Long, String> = emptyMap()
        private set

    private class Raw(val contact: Long, val account: String, val fixed: Boolean)
    private class Row(val id: Long, val raw: Long, val contact: Long, val type: String, val value: String)

    /** Every contact, or only [only]. Throws when a read fails, so that a failed read never looks like deleted contacts. */
    fun read(only: Long? = null): List<PhoneContact> {
        val raws = mutableMapOf<Long, Raw>()
        resolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME,
            RawContacts.RAW_CONTACT_IS_READ_ONLY), "${RawContacts.DELETED} = 0" + where(only, RawContacts.CONTACT_ID), null, null)!!.use { c ->
            while (c.moveToNext()) {
                val type = c.getString(2).orEmpty()
                raws[c.getLong(0)] = Raw(c.getLong(1), type + "|" + c.getString(3).orEmpty(), c.getInt(4) == 1 || NOT_OURS.containsMatchIn(type))
            }
        }
        if (only == null) accounts = raws.mapValues { it.value.account }
        val byContact = raws.entries.groupBy({ it.value.contact }, { it.key })
        val rows = rows(only).groupBy { it.contact }
        val out = mutableListOf<PhoneContact>()
        resolver.query(Contacts.CONTENT_URI, arrayOf(Contacts._ID, Contacts.DISPLAY_NAME_PRIMARY, Contacts.NAME_RAW_CONTACT_ID),
            "1 = 1" + where(only, Contacts._ID), null, null)!!.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val mine = byContact[id] ?: continue
                // Android takes a contact's name from the account that can be edited, if there is one
                val raw = c.getLong(2).takeIf { it in mine } ?: mine.first()
                val data = rows[id].orEmpty()
                fun all(type: String) = data.filter { it.type == type && it.value.isNotBlank() }.map { it.value.trim() }
                out += PhoneContact(id, raw, mine.toSet(), raws[raw]!!.account, ContactCard(ContactSync.clean(c.getString(1).orEmpty()),
                    all(Phone.CONTENT_ITEM_TYPE).distinctBy(ContactSync::phoneKey), all(Email.CONTENT_ITEM_TYPE).distinctBy(ContactSync::emailKey),
                    all(Organization.CONTENT_ITEM_TYPE).firstOrNull().orEmpty(), all(Note.CONTENT_ITEM_TYPE).firstOrNull().orEmpty()), raws[raw]!!.fixed)
            }
        }
        return out
    }

    private fun where(only: Long?, column: String) = if (only == null) "" else " AND $column = $only"

    /** Name, numbers, emails, organisation and notes; each keeps its text in DATA1. */
    private fun rows(only: Long?): List<Row> = resolver.query(Data.CONTENT_URI, arrayOf(Data._ID, Data.RAW_CONTACT_ID, Data.CONTACT_ID, Data.MIMETYPE, Data.DATA1),
        "${Data.MIMETYPE} IN (?, ?, ?, ?, ?)" + where(only, Data.CONTACT_ID),
        arrayOf(StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, Organization.CONTENT_ITEM_TYPE, Note.CONTENT_ITEM_TYPE), Data._ID)!!.use { c ->
        val out = mutableListOf<Row>()
        while (c.moveToNext()) out += Row(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3), c.getString(4).orEmpty())
        out
    }

    /** Adds a contact to [account]; returns its raw contact, or null when the phone refused it. */
    fun insert(card: ContactCard, account: String): Long? = runCatching {
        fun row(type: String, value: String, kind: Int? = null) = ContentProviderOperation.newInsert(Data.CONTENT_URI)
            .withValueBackReference(Data.RAW_CONTACT_ID, 0).withValue(Data.MIMETYPE, type).withValue(Data.DATA1, value)
            .apply { if (kind != null) withValue(Data.DATA2, kind) }.build()
        val ops = arrayListOf(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_TYPE, account.substringBefore('|').ifEmpty { null })
            .withValue(RawContacts.ACCOUNT_NAME, account.substringAfter('|').ifEmpty { null }).build(),
            row(StructuredName.CONTENT_ITEM_TYPE, card.name))
        card.phones.forEach { ops += row(Phone.CONTENT_ITEM_TYPE, it, Phone.TYPE_MOBILE) }
        card.emails.forEach { ops += row(Email.CONTENT_ITEM_TYPE, it, Email.TYPE_OTHER) }
        if (card.org.isNotBlank()) ops += row(Organization.CONTENT_ITEM_TYPE, card.org, Organization.TYPE_WORK)
        if (card.notes.isNotBlank()) ops += row(Note.CONTENT_ITEM_TYPE, card.notes)
        ContentUris.parseId(resolver.applyBatch(ContactsContract.AUTHORITY, ops)[0].uri!!)
    }.getOrNull()

    /** Changes only what differs, so labels, photo and the rest stay; true when the phone really has [to] afterwards. */
    fun update(contact: PhoneContact, to: ContactCard): Boolean = runCatching {
        val rows = rows(contact.id)
        val ops = arrayListOf<ContentProviderOperation>()
        fun insert(type: String, value: String, kind: Int?) {
            ops += ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, contact.raw)
                .withValue(Data.MIMETYPE, type).withValue(Data.DATA1, value).apply { if (kind != null) withValue(Data.DATA2, kind) }.build()
        }
        fun text(type: String, old: String, new: String, kind: Int?, row: Row?) {
            if (old.trim() == new.trim()) return
            if (row == null) insert(type, new, kind)
            else ops += ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Data.CONTENT_URI, row.id)).withValue(Data.DATA1, new).build()
        }
        fun list(type: String, wanted: List<String>, kind: Int, key: (String) -> String) {
            val here = rows.filter { it.type == type && it.value.isNotBlank() }
            val keys = wanted.map(key).toSet()
            here.filter { key(it.value) !in keys }.forEach { ops += ContentProviderOperation.newDelete(ContentUris.withAppendedId(Data.CONTENT_URI, it.id)).build() }
            val have = here.map { key(it.value) }.toSet()
            wanted.filter { key(it) !in have }.forEach { insert(type, it, kind) }
        }
        val old = contact.card
        text(StructuredName.CONTENT_ITEM_TYPE, old.name, to.name, null, rows.firstOrNull { it.type == StructuredName.CONTENT_ITEM_TYPE && it.raw == contact.raw })
        text(Organization.CONTENT_ITEM_TYPE, old.org, to.org, Organization.TYPE_WORK, rows.firstOrNull { it.type == Organization.CONTENT_ITEM_TYPE && it.value.isNotBlank() })
        text(Note.CONTENT_ITEM_TYPE, old.notes, to.notes, null, rows.firstOrNull { it.type == Note.CONTENT_ITEM_TYPE && it.value.isNotBlank() })
        list(Phone.CONTENT_ITEM_TYPE, to.phones, Phone.TYPE_MOBILE, ContactSync::phoneKey)
        list(Email.CONTENT_ITEM_TYPE, to.emails, Email.TYPE_OTHER, ContactSync::emailKey)
        resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        read(contact.id).singleOrNull()?.card?.same(to) == true
    }.getOrDefault(false)

    fun remove(contact: PhoneContact): Boolean =
        runCatching { resolver.delete(ContentUris.withAppendedId(Contacts.CONTENT_URI, contact.id), null, null) > 0 }.getOrDefault(false)

    private companion object {
        /** SIM cards hold only a name and a number, and messaging apps rewrite their contacts: read, never changed. */
        val NOT_OURS = Regex("sim|whatsapp|telegram|securesms|viber|threema", RegexOption.IGNORE_CASE)
    }
}

/**
 * Contacts: copies the contacts that the phone or Orto lacks to the other, then carries over later edits and deletions,
 * after asking. Opened from Orto; the list itself is the phone's own Contacts app.
 */
class ContactsActivity : LcdScreen() {
    override val screenTitle = "Contacts"
    override val needsNode: Boolean get() = OrtoKey.id(this)?.has("server") == false
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private val book by lazy { PhoneBook(applicationContext.contentResolver) }
    private var records: Map<String, JSONObject> = emptyMap() // Orto's contacts as last read, by soul
    private var busy: String? = null
    private var error: String? = null

    override fun build() {
        add(OrtoSync.buildBox(this, p, busy, error, "", showKeepLocalOption = true) { sync(it) })
        add(Lcd.wrapped(this, t("Sync copies the contacts each side lacks, then keeps edits and deletions aligned: name, numbers, emails, organisation and notes. Photos, addresses and birthdays stay on the phone. You see what will change before anything does."), p.dim))
    }

    private fun sync(id: JSONObject) {
        if (busy != null) return
        if (!allowed()) return requestPermissions(PERMISSIONS, 1)
        ask(t("Reading Orto…"), "ortoList", JSONArray().put(id).put("contacts")) { json ->
            val list = JSONArray(json)
            records = (0 until list.length()).map { list.getJSONObject(it) }.associateBy { it.getString("soul") }
            val links = OrtoKey.contactLinks(this)
            val keep = OrtoSync.keepLocal(this)
            background(t("Reading the phone's contacts…"), {
                val phone = book.read()
                val here = book.accounts
                val seen = here.values.toSet()
                // an account being removed or downloaded again shows no contacts: that is not a deletion
                phone to ContactSync.plan(phone, records.map { (soul, r) -> OrtoContact(soul, card(r), r.optBoolean("trash")) }, links, keep) { it.raw !in here && it.account in seen }
            }) { (phone, plan) ->
                OrtoKey.saveContactLinks(this, plan.links)
                if (plan.isEmpty) toast(t("Already in sync")) else confirm(id, plan, account(phone))
            }
        }
    }

    /** New contacts go where most of the phone's contacts are, such as the Google account. */
    private fun account(phone: List<PhoneContact>) = phone.filter { !it.fixed }.groupingBy { it.account }.eachCount().maxByOrNull { it.value }?.key ?: "|"

    private fun confirm(id: JSONObject, plan: ContactPlan, account: String) {
        fun names(list: List<ContactCard>) = list.take(8).joinToString("") { "\n- " + it.name.take(30) } + if (list.size > 8) "\n- …" else ""
        fun line(key: String, list: List<ContactCard>) = list.takeIf { it.isNotEmpty() }?.let { t(key, it.size) + names(it) }
        val lines = listOfNotNull(
            plan.newInOrto.size.takeIf { it > 0 }?.let { t("New in Orto: {0}", it) },
            plan.newOnPhone.size.takeIf { it > 0 }?.let { t("New in {0}: {1}", account.substringAfter('|').ifEmpty { t("Phone") }, it) },
            line("Updated in Orto: {0}", plan.edits.filter { it.toOrto }.map { it.merged }),
            line("Updated on the phone: {0}", plan.edits.filter { it.toPhone }.map { it.merged }),
            line("To Orto's trash: {0}", plan.trashOrto.map { it.card }),
            line("Deleted from the phone: {0}", plan.removePhone.map { it.card }))
        AlertDialog.Builder(this).setTitle(t("Sync phone and Orto")).setMessage(lines.joinToString("\n"))
            .setPositiveButton(t("Sync")) { _, _ -> apply(id, plan, account) }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun apply(id: JSONObject, plan: ContactPlan, account: String) {
        val app = applicationContext
        background(t("Saving on the phone…"), {
            val added = plan.newOnPhone.mapNotNull { o -> book.insert(o.card, account)?.let { ContactLink(it, account, o.soul, o.card) } }
            val stuck = plan.edits.filter { it.toPhone && !book.update(it.phone, it.merged) }.toSet()
            val kept = plan.removePhone.count { !book.remove(it) }
            // an edit that Orto still has to get is settled only once Orto has it
            val settled = plan.edits.filter { !it.toOrto && it !in stuck }.associate { it.link to it.merged }
            val links = plan.links.map { l -> settled[l]?.let { l.copy(base = it) } ?: l } + added
            OrtoKey.saveContactLinks(app, links) // here, so that leaving the screen does not lose it
            Triple(links, stuck, plan.newOnPhone.size - added.size + stuck.size + kept)
        }) { (links, stuck, failed) ->
            val done = if (failed == 0) t("Synced") else t("Synced, but {0} changes failed on the phone", failed)
            val edits = plan.edits.filter { it.toOrto }
            val items = JSONArray()
            plan.newInOrto.forEach { items.put(JSONObject().put("value", record(JSONObject().put("tags", JSONArray()).put("pub", "").put("addedAt", System.currentTimeMillis()), it.card))) }
            edits.forEach { items.put(JSONObject().put("soul", it.orto.soul).put("value", record(records[it.orto.soul]!!, it.merged))) }
            plan.trashOrto.forEach { items.put(JSONObject().put("soul", it.soul).put("value", JSONObject(records[it.soul]!!.toString()).put("trash", true))) }
            if (items.length() == 0) toast(done) else ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put("contacts").put(items)) { json ->
                val souls = JSONArray(json)
                val settled = edits.filter { it !in stuck && (it.toPhone || it.phone.card.same(it.merged)) }.associate { it.link to it.merged }
                OrtoKey.saveContactLinks(this, links.map { l -> settled[l]?.let { l.copy(base = it) } ?: l } +
                    plan.newInOrto.mapIndexed { i, c -> ContactLink(c.raw, c.account, souls.getString(i), c.card) })
                toast(done)
            }
        }
    }

    private fun card(r: JSONObject): ContactCard {
        fun list(key: String) = r.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }.orEmpty()
        return ContactCard(ContactSync.clean(r.optString("name")), list("phones").distinctBy(ContactSync::phoneKey), list("emails").distinctBy(ContactSync::emailKey),
            r.optString("org").trim(), r.optString("notes").trim())
    }

    /** [old] with the content of [card]; what only Orto keeps (tags, Orto username) stays. */
    private fun record(old: JSONObject, card: ContactCard) = JSONObject(old.toString()).put("name", card.name).put("phones", JSONArray(card.phones))
        .put("emails", JSONArray(card.emails)).put("org", card.org).put("notes", card.notes).put("trash", false)

    /** One engine call with a status line; [ok] gets the JSON answer. */
    private fun ask(label: String, method: String, args: JSONArray, ok: (String) -> Unit) {
        busy = label; error = null; render()
        engine.call(method, args) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess(ok).onFailure { error = OrtoKey.failed(this, it.message) }
            render()
        }
    }

    /** [work] off the main thread with a status line, then [ok] on it. */
    private fun <T> background(label: String, work: () -> T, ok: (T) -> Unit) {
        busy = label; error = null; render()
        Net.async(work) { r ->
            if (isDestroyed) return@async
            busy = null
            r.onSuccess(ok).onFailure { error = t("Could not read the phone's contacts") }
            render()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (allowed()) OrtoKey.id(this)?.let { sync(it) } else { error = t("Allow contacts access to sync them with Orto."); render() }
    }

    private fun allowed() = PERMISSIONS.all { Calls.allowed(this, it) }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    private companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
    }
}
