package com.chargewatch;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Versioned, transactional storage. Legacy files are imported once and never modified. */
final class HistoryStore extends SQLiteOpenHelper {
    private static final String TAG = "ChargeWatch";
    private static final String[] LEGACY_FILES = {"candles.csv", "events.jsonl", "changes.tsv", "sessions.jsonl"};
    private final File legacyDir;
    volatile String error = "";

    HistoryStore(Context context) {
        super(context.getApplicationContext(), "charge-history.db", null, 1);
        legacyDir = context.getApplicationContext().getFilesDir();
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE records(kind TEXT NOT NULL, id TEXT NOT NULL, t INTEGER NOT NULL, data TEXT NOT NULL, PRIMARY KEY(kind,id))");
        db.execSQL("CREATE INDEX records_time ON records(kind,t)");
        db.execSQL("CREATE TABLE telemetry(t INTEGER PRIMARY KEY, data TEXT NOT NULL, quality TEXT NOT NULL)");
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // No destructive fallback: future versions must migrate explicitly.
        throw new IllegalStateException("Unsupported history schema " + oldVersion + " -> " + newVersion);
    }

    void failure(String operation, Exception exception) {
        error = "История: ошибка " + operation + ". Проверьте свободное место; данные не очищены.";
        Log.e(TAG, "History " + operation + " failed", exception);
    }

    private static void put(SQLiteDatabase db, String kind, String id, long t, String json) {
        ContentValues values = new ContentValues();
        values.put("kind", kind); values.put("id", id); values.put("t", t); values.put("data", json);
        if (db.insertWithOnConflict("records", null, values, SQLiteDatabase.CONFLICT_REPLACE) < 0)
            throw new IllegalStateException("History write rejected");
    }

    boolean put(String kind, String id, long t, JSONObject json) {
        try { put(getWritableDatabase(), kind, id, t, json.toString()); return true; }
        catch (Exception e) { failure("записи", e); return false; }
    }

    List<JSONObject> read(String kind, long since) {
        ArrayList<JSONObject> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("records", new String[]{"id", "data"},
                "kind=? AND t>=?", new String[]{kind, String.valueOf(since)}, null, null, "t ASC, id ASC")) {
            while (cursor.moveToNext()) {
                try {
                    JSONObject object = new JSONObject(cursor.getString(1));
                    object.put("_id", cursor.getString(0));
                    result.add(object);
                } catch (Exception e) { failure("чтения записи", e); }
            }
        } catch (Exception e) { failure("чтения", e); }
        return result;
    }

    void telemetry(long t, JSONObject data, String quality) {
        try {
            ContentValues values = new ContentValues();
            values.put("t", t); values.put("data", data.toString()); values.put("quality", quality);
            if (getWritableDatabase().insertWithOnConflict("telemetry", null, values, SQLiteDatabase.CONFLICT_REPLACE) < 0)
                throw new IllegalStateException("Telemetry write rejected");
        } catch (Exception e) { failure("телеметрии", e); }
    }

    List<JSONObject> telemetrySince(long since, long until, int limit) {
        ArrayList<JSONObject> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("telemetry", new String[]{"t", "data", "quality"},
                "t>=? AND t<=?", new String[]{String.valueOf(since), String.valueOf(until)},
                null, null, "t ASC", String.valueOf(Math.min(20000, Math.max(1, limit))))) {
            while (c.moveToNext()) {
                JSONObject row = new JSONObject();
                row.put("t", c.getLong(0)); row.put("dps", new JSONObject(c.getString(1)));
                row.put("quality", c.getString(2)); result.add(row);
            }
        } catch (Exception e) { failure("чтения телеметрии", e); }
        return result;
    }

    boolean finishSession(String id, long t, JSONObject session) {
        SQLiteDatabase db = null;
        try {
            db = getWritableDatabase(); db.beginTransaction();
            put(db, "session", id, t, session.toString());
            // A completed session and removal of its recovery checkpoint are one transaction.
            db.delete("records", "kind=?", new String[]{"active"});
            db.setTransactionSuccessful(); return true;
        } catch (Exception e) { failure("завершения сессии", e); return false; }
        finally { if (db != null && db.inTransaction()) db.endTransaction(); }
    }

    void clearActive() {
        try { getWritableDatabase().delete("records", "kind=?", new String[]{"active"}); }
        catch (Exception e) { failure("сохранения состояния", e); }
    }

    void clear() {
        SQLiteDatabase db = null;
        try {
            db = getWritableDatabase(); db.beginTransaction();
            db.delete("records", "kind<>?", new String[]{"active"});
            db.delete("telemetry", null, null);
            // Keep import marker, original files and active checkpoint. Clearing history must not
            // resurrect old files or invalidate a currently running charging session.
            db.setTransactionSuccessful();
        } catch (Exception e) { failure("очистки", e); }
        finally { if (db != null && db.inTransaction()) db.endTransaction(); }
    }

    void migrateLegacy() {
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.rawQuery("SELECT v FROM meta WHERE k='legacy_import_v1'", null)) {
            if (c.moveToFirst()) return;
        }
        int imported = 0, invalid = 0;
        db.beginTransaction();
        try {
            File backup = backupLegacy();
            for (String filename : LEGACY_FILES) {
                File file = new File(backup, filename);
                if (!file.exists()) continue;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
                    String line; int lineNumber = 0;
                    while ((line = reader.readLine()) != null) {
                        lineNumber++;
                        if (line.trim().isEmpty()) continue;
                        JSONObject o; String kind, id; long t;
                        try {
                            if (filename.equals("candles.csv")) {
                                String[] f = line.split(",", -1);
                                if (f.length < 10) throw new IllegalArgumentException("Short candle");
                                o = new JSONObject(); t = Long.parseLong(f[0]); o.put("t", t);
                                String[] keys = {"vo","vh","vl","vc","ao","ah","al","ac"};
                                for (int i = 0; i < keys.length; i++) o.put(keys[i], Double.parseDouble(f[i + 1]));
                                o.put("n", Integer.parseInt(f[9])); o.put("hasV", o.optDouble("vh") > 0);
                                o.put("hasA", true); o.put("legacy", true);
                                kind = "candle"; id = String.valueOf(t);
                            } else if (filename.equals("changes.tsv")) {
                                String[] f = line.split("\t", -1);
                                if (f.length < 4) throw new IllegalArgumentException("Short change");
                                o = new JSONObject(); t = Long.parseLong(f[0]); o.put("t", t);
                                o.put("dp", f[1]); o.put("from", f[2]); o.put("to", f[3]);
                                kind = "change"; id = "legacy:" + lineNumber;
                            } else {
                                o = new JSONObject(line);
                                if (filename.equals("sessions.jsonl")) {
                                    kind = "session"; t = o.getLong("t0");
                                    id = "legacy:" + t + ":" + o.getLong("t1");
                                    o.put("id", id); o.put("startKnown", false); o.put("endKnown", false);
                                    o.put("coverageNote", "Импорт: полнота наблюдения и точность тарифного распределения не записывались");
                                    if (!o.has("kwhDay") && !o.has("kwhNight")) o.put("kwhUnknown", o.optDouble("kwh", 0));
                                } else {
                                    kind = "event"; t = o.getLong("t"); id = "legacy:" + lineNumber;
                                }
                            }
                            if (t <= 0) throw new IllegalArgumentException("Invalid timestamp");
                        } catch (Exception e) {
                            invalid++;
                            Log.w(TAG, "Skipped malformed legacy history: " + filename + " line " + lineNumber);
                            continue;
                        }
                        // A write failure aborts the transaction; only a malformed source line is skipped.
                        put(db, kind, id, t, o.toString()); imported++;
                    }
                }
            }
            ContentValues marker = new ContentValues(); marker.put("k", "legacy_import_v1");
            marker.put("v", "imported=" + imported + ", invalid=" + invalid);
            if (db.insertOrThrow("meta", null, marker) < 0) throw new IllegalStateException("Migration marker failed");
            db.setTransactionSuccessful();
            Log.i(TAG, "History migration: " + imported + " records, " + invalid + " malformed lines; originals retained");
            if (invalid > 0) error = "История: при импорте пропущено повреждённых строк: " + invalid + ". Исходные файлы сохранены.";
        } catch (Exception e) { failure("импорта", e); throw new IllegalStateException("History migration failed; source files retained", e); }
        finally { db.endTransaction(); }
    }

    private File backupLegacy() throws IOException {
        File dir = new File(legacyDir, "history-before-v1");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create history backup");
        for (String name : LEGACY_FILES) {
            File original = new File(legacyDir, name);
            if (!original.isFile()) continue;
            android.util.AtomicFile copy = new android.util.AtomicFile(new File(dir, name));
            FileOutputStream output = copy.startWrite();
            try {
                transfer(original, output);
                output.getFD().sync();
                copy.finishWrite(output);
            } catch (IOException e) {
                copy.failWrite(output);
                throw e;
            }
        }
        return dir;
    }

    /** Called under the History lock so no station writes can race the SQLite checkpoint. */
    void export(OutputStream output) throws IOException {
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor cursor = db.rawQuery("PRAGMA wal_checkpoint(FULL)", null)) {
            if (!cursor.moveToFirst() || cursor.getInt(0) != 0) throw new IOException("История занята, повторите экспорт");
        }
        ZipOutputStream zip = new ZipOutputStream(output);
        addFile(zip, "charge-history.db", new File(db.getPath()));
        File legacyBackup = new File(legacyDir, "history-before-v1");
        for (String name : LEGACY_FILES) addFile(zip, "legacy/" + name, new File(legacyBackup, name));
        zip.finish();
        zip.flush();
    }

    private static void addFile(ZipOutputStream zip, String entry, File file) throws IOException {
        if (!file.isFile()) return;
        zip.putNextEntry(new ZipEntry(entry));
        transfer(file, zip);
        zip.closeEntry();
    }

    private static void transfer(File file, OutputStream output) throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }
}
