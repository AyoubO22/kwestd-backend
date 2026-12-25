package be.ayoubo.kwestd.reco;

/** Turns a library entry into the one signal the model was trained on: hours played. */
final class PlaySignal {

    // Players often finish or rate a game without logging time. These stand in for the missing hours.
    private static final double LIKED_HOURS = 20;
    private static final double PLAYING_HOURS = 2;

    private PlaySignal() {}

    /** Equivalent hours, or 0 when the entry says nothing positive about the player's taste. */
    static double hours(String status, double rating, int playMinutes, boolean favorite) {
        double hours = playMinutes / 60.0;
        boolean disliked = rating > 0 && rating <= 2.5;
        boolean liked = favorite || rating >= 4 || status.equals("completed") || status.equals("platinum");
        if (disliked || (status.equals("shelved") && !liked)) {
            return 0;
        }
        if (liked) {
            return Math.max(hours, LIKED_HOURS);
        }
        return status.equals("playing") ? Math.max(hours, PLAYING_HOURS) : hours;
    }
}
