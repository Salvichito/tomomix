package javax.microedition.rms;
/** Records live in the VM, which hands them to the app to save. */
public class RecordStore {
    private final int handle;
    private RecordStore(int h) { handle = h; }
    private static native int open(String name, boolean create);
    public static RecordStore openRecordStore(String name, boolean create) throws RecordStoreException {
        int h = open(name, create);
        if (h < 0) throw new RecordStoreNotFoundException(name);
        return new RecordStore(h);
    }
    public static native void deleteRecordStore(String name) throws RecordStoreException;
    public static native String[] listRecordStores();
    public void closeRecordStore() {}
    public native int addRecord(byte[] b, int off, int n) throws RecordStoreException;
    public native void setRecord(int id, byte[] b, int off, int n) throws RecordStoreException;
    public native byte[] getRecord(int id) throws RecordStoreException;
    public int getRecord(int id, byte[] buf, int off) throws RecordStoreException {
        byte[] r = getRecord(id);
        if (r == null) return 0;
        System.arraycopy(r, 0, buf, off, r.length); return r.length;
    }
    public int getRecordSize(int id) throws RecordStoreException { byte[] r = getRecord(id); return r == null ? 0 : r.length; }
    public native int getNumRecords();
    public native int getNextRecordID();
    public native void deleteRecord(int id) throws RecordStoreException;
    public int getSize() { return 0; }
    public int getSizeAvailable() { return 64 * 1024; }
    public String getName() { return ""; }
}
