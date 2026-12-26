package mt.tagseek;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** Exposes only the app's temporary catch image to the selected camera app via a URI grant. */
public class CatchPhotoProvider extends ContentProvider {
  static final Uri URI = Uri.parse("content://mt.tagseek.photos/catch.jpg");

  @Override
  public boolean onCreate() {
    return true;
  }

  private File image(Uri uri) throws FileNotFoundException {
    if (!URI.equals(uri)) throw new FileNotFoundException("Unknown photo URI");
    return new File(getContext().getCacheDir(), "catch.jpg");
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    File f = image(uri);
    int flags;
    if ("r".equals(mode)) flags = ParcelFileDescriptor.MODE_READ_ONLY;
    else if ("w".equals(mode) || "wt".equals(mode))
      flags =
          ParcelFileDescriptor.MODE_WRITE_ONLY
              | ParcelFileDescriptor.MODE_CREATE
              | ParcelFileDescriptor.MODE_TRUNCATE;
    else if ("rw".equals(mode) || "rwt".equals(mode))
      flags =
          ParcelFileDescriptor.MODE_READ_WRITE
              | ParcelFileDescriptor.MODE_CREATE
              | ("rwt".equals(mode) ? ParcelFileDescriptor.MODE_TRUNCATE : 0);
    else throw new FileNotFoundException("Unsupported mode");
    return ParcelFileDescriptor.open(f, flags);
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
    try {
      File f = image(uri);
      String[] cols =
          projection != null
              ? projection
              : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
      Object[] row = new Object[cols.length];
      for (int i = 0; i < cols.length; i++) {
        if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = "catch.jpg";
        else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
      }
      MatrixCursor c = new MatrixCursor(cols);
      c.addRow(row);
      return c;
    } catch (FileNotFoundException e) {
      return null;
    }
  }

  @Override
  public String getType(Uri uri) {
    return URI.equals(uri) ? "image/jpeg" : null;
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] args) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int delete(Uri uri, String selection, String[] args) {
    throw new UnsupportedOperationException();
  }
}
