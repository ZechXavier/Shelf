package dev.roy.applibrary.lsp.route2;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import java.util.function.Consumer;

/** OEM StateManager can call onAnimationEnd(null) even though SDK stubs say NonNull.
 * The Java boundary forwards null instead of crashing the Launcher at a Kotlin parameter check. */
final class Route2NullableAnimatorCallbacks extends AnimatorListenerAdapter {
    private final Consumer<Animator> started;
    private final Consumer<Animator> cancelled;
    private final Consumer<Animator> ended;

    Route2NullableAnimatorCallbacks(Consumer<Animator> started,
                                    Consumer<Animator> cancelled,
                                    Consumer<Animator> ended) {
        this.started = started;
        this.cancelled = cancelled;
        this.ended = ended;
    }

    @Override public void onAnimationStart(Animator animation) { started.accept(animation); }
    @Override public void onAnimationCancel(Animator animation) { cancelled.accept(animation); }
    @Override public void onAnimationEnd(Animator animation) { ended.accept(animation); }
}
