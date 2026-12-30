package com.wasil.contacts;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Local SQLite store. All methods may block; call them off the UI thread.
 * Duplicate identity is the canonical phone key (see {@link PhoneNumbers}),
 * computed with the user's optional default country code.
 */
public final class ContactStore extends SQLiteOpenHelper {
    private static final String DB_NAME = "jahati_local.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE = "contacts";
    private static final String[] COLUMNS =
            {"id", "name", "phone", "phone_key", "group_name", "created_at"};

    public ContactStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "name TEXT NOT NULL," +
                "phone TEXT NOT NULL," +
                "phone_key TEXT NOT NULL UNIQUE," +
                "group_name TEXT NOT NULL DEFAULT ''," +
                "created_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX contacts_name_idx ON " + TABLE + "(name COLLATE NOCASE)");
        db.execSQL("CREATE INDEX contacts_group_idx ON " + TABLE + "(group_name COLLATE NOCASE)");
        db.execSQL("CREATE INDEX contacts_key_idx ON " + TABLE + "(phone_key)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Keep user records when future schema migrations are added.
    }

    // ------------------------------------------------------------------ add

    /** Returns the inserted row id, or -1 when duplicate or invalid. */
    public long add(String name, String phone, String groupName, String defaultCode) {
        SQLiteDatabase db = getWritableDatabase();
        return insert(db, name, phone, groupName, defaultCode);
    }

    private long insert(SQLiteDatabase db, String name, String phone,
                        String groupName, String defaultCode) {
        String displayPhone = PhoneNumbers.display(phone);
        if (!PhoneNumbers.isValid(displayPhone, defaultCode)) return -1;
        ContentValues values = new ContentValues();
        values.put("name", clean(name));
        values.put("phone", displayPhone);
        values.put("phone_key", PhoneNumbers.canonicalKey(displayPhone, defaultCode));
        values.put("group_name", clean(groupName));
        values.put("created_at", System.currentTimeMillis());
        return db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    /**
     * Imports mapped rows inside one transaction.
     * Returns {added, duplicates, invalid}.
     */
    public int[] importAll(List<CsvCodec.ImportRow> rows, String defaultCode) {
        int added = 0, duplicates = 0, invalid = 0;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (CsvCodec.ImportRow row : rows) {
                if (!PhoneNumbers.isValid(row.phone, defaultCode)) {
                    invalid++;
                } else if (insert(db, row.name, row.phone, row.groupName, defaultCode) >= 0) {
                    added++;
                } else {
                    duplicates++;
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return new int[]{added, duplicates, invalid};
    }

    // --------------------------------------------------------------- update

    /** Returns 1 on success, -1 when the new number duplicates another
     *  contact, -2 when the number is invalid. */
    public int update(long id, String name, String phone, String groupName, String defaultCode) {
        String displayPhone = PhoneNumbers.display(phone);
        if (!PhoneNumbers.isValid(displayPhone, defaultCode)) return -2;
        String key = PhoneNumbers.canonicalKey(displayPhone, defaultCode);
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor cursor = db.query(TABLE, new String[]{"id"},
                "phone_key=? AND id<>?", new String[]{key, String.valueOf(id)},
                null, null, null)) {
            if (cursor.moveToFirst()) return -1;
        }
        ContentValues values = new ContentValues();
        values.put("name", clean(name));
        values.put("phone", displayPhone);
        values.put("phone_key", key);
        values.put("group_name", clean(groupName));
        return db.update(TABLE, values, "id=?", new String[]{String.valueOf(id)}) > 0 ? 1 : -2;
    }

    // --------------------------------------------------------------- delete

    public boolean delete(long id) {
        return getWritableDatabase().delete(TABLE, "id=?",
                new String[]{String.valueOf(id)}) > 0;
    }

    public int deleteMany(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        SQLiteDatabase db = getWritableDatabase();
        int deleted = 0;
        db.beginTransaction();
        try {
            for (Long id : ids) {
                deleted += db.delete(TABLE, "id=?", new String[]{String.valueOf(id)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return deleted;
    }

    public int deleteAll() {
        return getWritableDatabase().delete(TABLE, null, null);
    }

    // ---------------------------------------------------------------- query

    public int count() {
        try (Cursor cursor = getReadableDatabase()
                .rawQuery("SELECT COUNT(*) FROM " + TABLE, null)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    public int countFiltered(String query, String groupFilter) {
        StringBuilder selection = new StringBuilder();
        List<String> args = new ArrayList<>();
        appendFilter(selection, args, query, groupFilter);
        String sql = "SELECT COUNT(*) FROM " + TABLE
                + (selection.length() == 0 ? "" : " WHERE " + selection);
        try (Cursor cursor = getReadableDatabase()
                .rawQuery(sql, args.toArray(new String[0]))) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    /**
     * One page of contacts matching the search text and group filter.
     * Search digits are normalized (Arabic-Indic input matches Latin-stored
     * numbers) and LIKE wildcards in the query are escaped.
     */
    public List<ContactRecord> find(String query, String groupFilter, int limit, int offset) {
        StringBuilder selection = new StringBuilder();
        List<String> args = new ArrayList<>();
        appendFilter(selection, args, query, groupFilter);
        List<ContactRecord> records = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query(TABLE, COLUMNS,
                selection.length() == 0 ? null : selection.toString(),
                args.toArray(new String[0]), null, null,
                "name COLLATE NOCASE ASC, created_at DESC",
                offset + "," + limit)) {
            while (cursor.moveToNext()) records.add(fromCursor(cursor));
        }
        return records;
    }

    public List<ContactRecord> findAll() {
        return find("", null, Integer.MAX_VALUE, 0);
    }

    public List<String> groups() {
        List<String> groups = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT DISTINCT group_name FROM " + TABLE
                        + " WHERE group_name<>'' ORDER BY group_name COLLATE NOCASE ASC", null)) {
            while (cursor.moveToNext()) groups.add(cursor.getString(0));
        }
        return groups;
    }

    private void appendFilter(StringBuilder selection, List<String> args,
                              String query, String groupFilter) {
        if (groupFilter != null && !groupFilter.isEmpty()) {
            selection.append("group_name=?");
            args.add(groupFilter);
        }
        String q = query == null ? "" : PhoneNumbers.normalizeDigitsInText(query.trim());
        if (!q.isEmpty()) {
            if (selection.length() > 0) selection.append(" AND ");
            String textPattern = "%" + PhoneNumbers.escapeLike(q) + "%";
            String digits = PhoneNumbers.asciiDigits(q);
            String digitPattern = digits.isEmpty() ? textPattern : "%" + digits + "%";
            selection.append("(name LIKE ? ESCAPE '\\' OR group_name LIKE ? ESCAPE '\\'"
                    + " OR phone LIKE ? ESCAPE '\\' OR phone_key LIKE ? ESCAPE '\\')");
            args.add(textPattern);
            args.add(textPattern);
            args.add(digitPattern);
            args.add(digitPattern);
        }
    }

    private ContactRecord fromCursor(Cursor cursor) {
        return new ContactRecord(cursor.getLong(0), cursor.getString(1),
                cursor.getString(2), cursor.getString(4), cursor.getLong(5));
    }


    /** All canonical keys currently stored (for import preview duplicates). */
    public Set<String> existingKeys() {
        Set<String> keys = new HashSet<>();
        try (Cursor cursor = getReadableDatabase().query(TABLE,
                new String[]{"phone_key"}, null, null, null, null, null)) {
            while (cursor.moveToNext()) keys.add(cursor.getString(0));
        }
        return keys;
    }

    public List<ContactRecord> findByGroup(String groupName) {
        return find("", groupName, Integer.MAX_VALUE, 0);
    }

    public List<ContactRecord> findByIds(Collection<Long> ids) {
        List<ContactRecord> records = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return records;
        StringBuilder placeholders = new StringBuilder();
        List<String> args = new ArrayList<>();
        for (Long id : ids) {
            if (placeholders.length() > 0) placeholders.append(',');
            placeholders.append('?');
            args.add(String.valueOf(id));
        }
        try (Cursor cursor = getReadableDatabase().query(TABLE, COLUMNS,
                "id IN (" + placeholders + ")", args.toArray(new String[0]),
                null, null, "name COLLATE NOCASE ASC")) {
            while (cursor.moveToNext()) records.add(fromCursor(cursor));
        }
        return records;
    }

    // ---------------------------------------------------------------- rekey

    /**
     * Recomputes every canonical key under a new default country code inside
     * one transaction, merging duplicates that now collide (earliest record
     * wins). Returns how many records were merged away.
     */
    public int rekey(String newDefaultCode) {
        SQLiteDatabase db = getWritableDatabase();
        int merged = 0;
        db.beginTransaction();
        try {
            List<long[]> idsAndCreated = new ArrayList<>();
            List<String> phones = new ArrayList<>();
            try (Cursor cursor = db.query(TABLE, new String[]{"id", "phone", "created_at"},
                    null, null, null, null, "created_at ASC, id ASC")) {
                while (cursor.moveToNext()) {
                    idsAndCreated.add(new long[]{cursor.getLong(0), cursor.getLong(2)});
                    phones.add(cursor.getString(1));
                }
            }
            Map<String, Long> keepByKey = new HashMap<>();
            List<Long> keepIds = new ArrayList<>();
            List<String> keepKeys = new ArrayList<>();
            for (int i = 0; i < idsAndCreated.size(); i++) {
                long id = idsAndCreated.get(i)[0];
                String key = PhoneNumbers.canonicalKey(phones.get(i), newDefaultCode);
                if (keepByKey.containsKey(key)) {
                    db.delete(TABLE, "id=?", new String[]{String.valueOf(id)});
                    merged++;
                } else {
                    keepByKey.put(key, id);
                    keepIds.add(id);
                    keepKeys.add(key);
                }
            }
            // Two passes with temporary keys avoid UNIQUE collisions mid-update.
            for (Long id : keepIds) {
                ContentValues values = new ContentValues();
                values.put("phone_key", "tmp:" + id);
                db.update(TABLE, values, "id=?", new String[]{String.valueOf(id)});
            }
            for (int i = 0; i < keepIds.size(); i++) {
                ContentValues values = new ContentValues();
                values.put("phone_key", keepKeys.get(i));
                db.update(TABLE, values, "id=?",
                        new String[]{String.valueOf(keepIds.get(i))});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return merged;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
