package org.telegram.tv.login;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;

import org.telegram.messenger.UserConfig;
import org.telegram.messenger.tv.R;
import org.telegram.tv.login.TvLoginActivity;
import org.telegram.tv.activity.TvMainActivity;

public class TvLaunchActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_tv_launch);

        ImageView planeView = findViewById(R.id.splash_plane);
        ImageView tvView    = findViewById(R.id.splash_tv);
        View      titleView = findViewById(R.id.splash_title); // name and subtitle

        if (animationsOff()) {
            // With the animations off (developer options) the plane lands at once, but what comes
            // next stays on its first frame: only the plane would be seen. Show the end directly.
            planeView.setAlpha(0f);
            tvView.setAlpha(1f);
            titleView.setAlpha(1f);
            handler.postDelayed(this::redirect, 900);
            return;
        }

        // Wait for layout so display metrics are valid, then start the animation.
        planeView.post(() -> {
            float screenWidth = getResources().getDisplayMetrics().widthPixels;
            planeView.setTranslationX(-screenWidth);

            // Phase 1 — paper plane flies in from the left (700 ms)
            planeView.animate()
                .translationX(0f)
                .setDuration(700)
                .setInterpolator(new DecelerateInterpolator(2f))
                .withEndAction(() -> {
                    // Phase 2 — plane disappears, TV icon scales in (350 ms)
                    planeView.animate().alpha(0f).setDuration(200).start();
                    tvView.setScaleX(0.7f);
                    tvView.setScaleY(0.7f);
                    tvView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(350).start();

                    // Phase 3 — app title fades in (400 ms, delayed 150 ms)
                    titleView.animate().alpha(1f).setDuration(400).setStartDelay(150).start();

                    // Phase 4 — redirect after the animation settles
                    handler.postDelayed(this::redirect, 900);
                })
                .start();
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
    }

    private boolean animationsOff() {
        return Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    private void redirect() {
        if (isFinishing()) return;
        // Load the account before asking whether it is logged in. The library does it only when it
        // creates ConnectionsManager, a few seconds after the start: a splash that ends sooner would
        // send a logged-in TV to the login screen (see TvLoginActivity). Account 0 first: it reads
        // which account is selected.
        UserConfig.getInstance(0).loadConfig();
        UserConfig.getInstance(UserConfig.selectedAccount).loadConfig();
        Class<?> target = UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated()
            ? TvMainActivity.class
            : TvLoginActivity.class;
        startActivity(new Intent(this, target));
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }
}
