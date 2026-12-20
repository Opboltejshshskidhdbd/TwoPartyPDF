package com.twoparty.pdfreader;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * SQLite storage for folders, books and reading progress.
 */
public class DBHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "StudyOrganizer.db";
    private static final int DB_VERSION = 4;

    private static final String TABLE_ITEMS = "items";
    private static final String TABLE_HISTORY = "history";

    private static final String COL_ID = "ID";
    private static final String COL_NAME = "NAME";
    private static final String COL_PATH = "PATH";
    private static final String COL_PARENT_ID = "PARENT_ID";
    private static final String COL_SYNC_ID = "SYNC_ID";
    private static final String COL_UPDATED_AT = "UPDATED_AT";
    private static final String COL_ITEM_ID = "ITEM_ID";
    private static final String COL_LAST_PAGE = "LAST_PAGE";
    private static final String COL_TIMESTAMP = "TIMESTAMP";

    public DBHelper(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_ITEMS + " ("
                + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_NAME + " TEXT NOT NULL, "
                + COL_PATH + " TEXT, "
                + COL_PARENT_ID + " INTEGER NOT NULL DEFAULT 0, "
                + COL_SYNC_ID + " TEXT NOT NULL UNIQUE, "
                + COL_UPDATED_AT + " INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE " + TABLE_HISTORY + " ("
                + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_ITEM_ID + " INTEGER NOT NULL UNIQUE, "
                + COL_LAST_PAGE + " INTEGER NOT NULL DEFAULT 1, "
                + COL_TIMESTAMP + " INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_parent ON " + TABLE_ITEMS + " (" + COL_PARENT_ID + ")");
        createSyncTombstones(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_HISTORY + " ("
                    + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + COL_ITEM_ID + " INTEGER NOT NULL UNIQUE, "
                    + COL_LAST_PAGE + " INTEGER NOT NULL DEFAULT 1, "
                    + COL_TIMESTAMP + " INTEGER NOT NULL DEFAULT 0)");
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE " + TABLE_ITEMS + " ADD COLUMN " + COL_SYNC_ID + " TEXT");
            db.execSQL("ALTER TABLE " + TABLE_ITEMS + " ADD COLUMN " + COL_UPDATED_AT
                    + " INTEGER NOT NULL DEFAULT 0");
            List<Integer> itemIds = new ArrayList<>();
            try (Cursor cursor = db.query(TABLE_ITEMS, new String[]{COL_ID}, null, null, null, null, null)) {
                while (cursor.moveToNext()) {
                    itemIds.add(cursor.getInt(0));
                }
            }
            for (Integer itemId : itemIds) {
                ContentValues values = new ContentValues();
                values.put(COL_SYNC_ID, UUID.randomUUID().toString());
                values.put(COL_UPDATED_AT, System.currentTimeMillis());
                db.update(TABLE_ITEMS, values, COL_ID + " = ?", new String[]{String.valueOf(itemId)});
            }
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_parent ON " + TABLE_ITEMS + " (" + COL_PARENT_ID + ")");
        createSyncTombstones(db);
    }

    private void createSyncTombstones(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_tombstones ("
                + "SYNC_ID TEXT PRIMARY KEY, "
                + "DELETED_AT INTEGER NOT NULL)");
    }

    public long insertItem(String name, String path, int parentId) {
        ContentValues values = new ContentValues();
        values.put(COL_NAME, name);
        values.put(COL_PATH, path);
        values.put(COL_PARENT_ID, parentId);
        values.put(COL_SYNC_ID, UUID.randomUUID().toString());
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        return getWritableDatabase().insertOrThrow(TABLE_ITEMS, null, values);
    }

    public void updateItemName(int id, String name) {
        ContentValues values = new ContentValues();
        values.put(COL_NAME, name);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        getWritableDatabase().update(TABLE_ITEMS, values, COL_ID + " = ?", new String[]{String.valueOf(id)});
    }

    /** Direct children of a folder, folders first and each group alphabetically. */
    public List<StudyItem> getItemsInFolder(int parentId) {
        List<StudyItem> items = new ArrayList<>();
        String order = "CASE WHEN " + COL_PATH + " IS NULL THEN 0 ELSE 1 END, " + COL_NAME + " COLLATE NOCASE ASC";
        try (Cursor cursor = getReadableDatabase().query(TABLE_ITEMS,
                new String[]{COL_ID, COL_NAME, COL_PATH, COL_PARENT_ID},
                COL_PARENT_ID + " = ?",
                new String[]{String.valueOf(parentId)},
                null, null, order)) {
            while (cursor.moveToNext()) {
                items.add(readItem(cursor));
            }
        }
        return items;
    }

    /** Most recently read books, newest first. */
    public List<StudyItem> getRecentItems() {
        List<StudyItem> items = new ArrayList<>();
        String query = "SELECT i." + COL_ID + ", i." + COL_NAME + ", i." + COL_PATH + ", i." + COL_PARENT_ID
                + ", h." + COL_LAST_PAGE
                + " FROM " + TABLE_HISTORY + " h INNER JOIN " + TABLE_ITEMS + " i ON i." + COL_ID + " = h." + COL_ITEM_ID
                + " ORDER BY h." + COL_TIMESTAMP + " DESC LIMIT 12";
        try (Cursor cursor = getReadableDatabase().rawQuery(query, null)) {
            while (cursor.moveToNext()) {
                items.add(readItem(cursor));
            }
        }
        return items;
    }

    /** Deletes an item, every descendant folder and all related reading history. */
    public void deleteItemRecursive(int id) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            deleteSubtree(db, id);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void deleteSubtree(SQLiteDatabase db, int id) {
        try (Cursor cursor = db.query(TABLE_ITEMS, new String[]{COL_SYNC_ID}, COL_ID + " = ?",
                new String[]{String.valueOf(id)}, null, null, null)) {
            if (cursor.moveToFirst()) {
                ContentValues tombstone = new ContentValues();
                tombstone.put("SYNC_ID", cursor.getString(0));
                tombstone.put("DELETED_AT", System.currentTimeMillis());
                db.insertWithOnConflict("sync_tombstones", null, tombstone, SQLiteDatabase.CONFLICT_REPLACE);
            }
        }
        List<Integer> childIds = new ArrayList<>();
        try (Cursor cursor = db.query(TABLE_ITEMS, new String[]{COL_ID},
                COL_PARENT_ID + " = ?", new String[]{String.valueOf(id)}, null, null, null)) {
            while (cursor.moveToNext()) {
                childIds.add(cursor.getInt(0));
            }
        }
        for (Integer childId : childIds) {
            deleteSubtree(db, childId);
        }
        db.delete(TABLE_HISTORY, COL_ITEM_ID + " = ?", new String[]{String.valueOf(id)});
        db.delete(TABLE_ITEMS, COL_ID + " = ?", new String[]{String.valueOf(id)});
    }

    public void updateHistory(int itemId, int page) {
        ContentValues values = new ContentValues();
        values.put(COL_ITEM_ID, itemId);
        values.put(COL_LAST_PAGE, Math.max(1, page));
        values.put(COL_TIMESTAMP, System.currentTimeMillis());
        getWritableDatabase().replace(TABLE_HISTORY, null, values);
    }

    public int getLastPage(int itemId) {
        try (Cursor cursor = getReadableDatabase().query(TABLE_HISTORY,
                new String[]{COL_LAST_PAGE},
                COL_ITEM_ID + " = ?",
                new String[]{String.valueOf(itemId)},
                null, null, null)) {
            if (cursor.moveToFirst()) {
                return Math.max(1, cursor.getInt(0));
            }
        }
        return 1;
    }

    private StudyItem readItem(Cursor cursor) {
        int id = cursor.getInt(0);
        String name = cursor.getString(1);
        String path = cursor.isNull(2) ? null : cursor.getString(2);
        int parentId = cursor.getInt(3);
        int lastPage = cursor.getColumnCount() > 4 && !cursor.isNull(4) ? cursor.getInt(4) : -1;
        return new StudyItem(id, name, path, parentId, lastPage);
    }
}
