package com.paolo.photodatefixer;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.PendingIntent;
import android.app.TimePickerDialog;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.exifinterface.media.ExifInterface;

import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Collections;
import java.util.Locale;
import java.util.TimeZone;

public class MainActivity extends Activity {

    private static final int REQ_PICK = 1;
    private static final int REQ_WRITE = 2;

    private final Calendar cal = Calendar.getInstance();
    private final SimpleDateFormat exifFmt = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US);
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd/MM/yyyy", Locale.ITALY);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.ITALY);

    private LinearLayout root;
    private TextView info;
    private TextView status;
    private Button btnDate;
    private Button btnTime;
    private Button btnApply;

    private Uri pickedUri;   // URI scelto dall'utente
    private Uri mediaUri;    // URI MediaStore equivalente (se trovato)
    private String scanPath; // percorso da riscansionare (solo provider esterno)

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView sv = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(20));
        sv.addView(root);
        setContentView(sv);

        TextView hint = new TextView(this);
        hint.setText("1. Scegli la foto (dal selettore, sezione Immagini o DCIM/Camera)\n"
                + "2. Imposta data e ora\n"
                + "3. Applica");
        hint.setTextSize(15);
        root.addView(hint);

        button("Scegli foto", v -> pick());

        info = new TextView(this);
        info.setTextSize(15);
        info.setPadding(0, dp(14), 0, dp(4));
        info.setText("Nessuna foto selezionata.");
        root.addView(info);

        btnDate = button("", v -> pickDate());
        btnTime = button("", v -> pickTime());
        button("Usa adesso", v -> {
            cal.setTimeInMillis(System.currentTimeMillis());
            refresh();
        });
        btnApply = button("Applica alla foto", v -> apply());
        btnApply.setEnabled(false);

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, dp(16), 0, 0);
        root.addView(status);

        refresh();
    }

    // ---------- UI helpers ----------

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        root.addView(b, lp);
        return b;
    }

    private void refresh() {
        btnDate.setText("Data: " + dateFmt.format(cal.getTime()));
        btnTime.setText("Ora: " + timeFmt.format(cal.getTime()));
    }

    private void setStatus(String s) {
        status.setText(s);
    }

    private void pickDate() {
        new DatePickerDialog(this, (v, y, m, d) -> {
            cal.set(y, m, d);
            refresh();
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void pickTime() {
        new TimePickerDialog(this, (v, h, mi) -> {
            cal.set(Calendar.HOUR_OF_DAY, h);
            cal.set(Calendar.MINUTE, mi);
            cal.set(Calendar.SECOND, 0);
            refresh();
        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show();
    }

    // ---------- Scelta foto ----------

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) {
            onPicked(data.getData());
        } else if (req == REQ_WRITE) {
            if (res == RESULT_OK) {
                writeTo(mediaUri);
            } else {
                setStatus("Permesso di modifica negato.");
            }
        }
    }

    private void onPicked(Uri u) {
        pickedUri = u;
        mediaUri = null;
        scanPath = null;
        try {
            String auth = u.getAuthority();
            if ("com.android.providers.media.documents".equals(auth)) {
                String docId = DocumentsContract.getDocumentId(u); // es. image:1234
                String[] p = docId.split(":");
                if (p.length == 2 && p[0].equals("image")) {
                    mediaUri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Long.parseLong(p[1]));
                }
            } else if ("media".equals(auth)) {
                mediaUri = u;
            } else if ("com.android.externalstorage.documents".equals(auth)) {
                String docId = DocumentsContract.getDocumentId(u); // es. primary:DCIM/Camera/x.jpg
                if (docId.startsWith("primary:")) {
                    scanPath = "/storage/emulated/0/" + docId.substring("primary:".length());
                }
            }
        } catch (Exception ignored) {
        }

        String cur = readExifDate(u);
        info.setText(displayName(u) + "\nData attuale (EXIF): " + (cur == null ? "nessuna" : cur));
        btnApply.setEnabled(true);
        setStatus("");
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return String.valueOf(u.getLastPathSegment());
    }

    private String readExifDate(Uri u) {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) return null;
            ExifInterface e = new ExifInterface(in);
            String s = e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (s == null) s = e.getAttribute(ExifInterface.TAG_DATETIME);
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- Scrittura ----------

    private void apply() {
        if (pickedUri == null) return;
        if (mediaUri != null) {
            // Foto di proprieta' di un'altra app: serve il permesso di modifica di sistema.
            try {
                PendingIntent pi = MediaStore.createWriteRequest(
                        getContentResolver(), Collections.singletonList(mediaUri));
                startIntentSenderForResult(pi.getIntentSender(), REQ_WRITE, null, 0, 0, 0);
            } catch (Exception e) {
                setStatus("Errore richiesta permesso: " + e.getMessage());
            }
        } else {
            writeTo(pickedUri);
        }
    }

    private String tzOffset(long millis) {
        int off = TimeZone.getDefault().getOffset(millis) / 60000;
        String sign = off < 0 ? "-" : "+";
        off = Math.abs(off);
        return String.format(Locale.US, "%s%02d:%02d", sign, off / 60, off % 60);
    }

    private void writeTo(Uri target) {
        if (target == null) {
            setStatus("Nessuna foto selezionata.");
            return;
        }
        long millis = cal.getTimeInMillis();
        String stamp = exifFmt.format(cal.getTime());
        String offset = tzOffset(millis);

        try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(target, "rw")) {
            if (pfd == null) throw new IOException("file non apribile in scrittura");
            ExifInterface exif = new ExifInterface(pfd.getFileDescriptor());
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME, stamp);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset);
            exif.saveAttributes();
        } catch (Exception e) {
            setStatus("Errore: " + e.getMessage()
                    + "\n(Il formato deve essere JPEG/PNG/WebP, e la foto non deve venire da Google Foto.)");
            return;
        }

        if (mediaUri != null) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DATE_TAKEN, millis);
                v.put(MediaStore.MediaColumns.DATE_MODIFIED, millis / 1000);
                getContentResolver().update(mediaUri, v, null, null);
            } catch (Exception ignored) {
            }
        } else if (scanPath != null) {
            MediaScannerConnection.scanFile(this, new String[]{scanPath}, null, null);
        }

        info.setText(displayName(pickedUri) + "\nData attuale (EXIF): " + stamp);
        setStatus("Fatto: data impostata a " + stamp
                + ".\nApri la galleria; se non si aggiorna subito, chiudila e riaprila.");
    }
}
