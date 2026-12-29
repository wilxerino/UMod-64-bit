package umod.make;

/** One note of a song being imported: MIDI pitch, 0..1 loudness, seconds, and beats once a beat grid is known. */
public final class Note implements Comparable<Note> {
    public static final int UNKNOWN = 0, MELODY = 1, BASS = 2, INNER = 3;

    public double start, end, beat, beatEnd;
    public int pitch;
    public float loud;
    /** The part it plays in the arrangement, one of the above. */
    public int role;
    /** Which instrument of a MIDI file plays it; only meant for Parts. */
    int part;
    /** How sure Listen is that the lead line, or the bass, plays this note: 0..1, 0 = no idea. */
    public float lead, bass;

    public Note(double start, double end, int pitch, float loud) { this.start = start; this.end = end; this.pitch = pitch; this.loud = loud; }

    public Note(Note n) { this(n.start, n.end, n.pitch, n.loud); beat = n.beat; beatEnd = n.beatEnd; role = n.role; lead = n.lead; bass = n.bass; part = n.part; }

    @Override public int compareTo(Note o) { return start != o.start ? Double.compare(start, o.start) : pitch - o.pitch; }
}
