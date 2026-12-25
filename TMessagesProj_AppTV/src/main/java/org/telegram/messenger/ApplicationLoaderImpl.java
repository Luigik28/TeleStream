package org.telegram.messenger;

import org.telegram.messenger.tv.BuildConfig;
import org.telegram.tv.LogCleanup;
import org.telegram.tv.MessageAlerts;
import org.telegram.tv.Problems;
import org.telegram.tv.update.SilentUpdate;
import org.telegram.tv.update.Updater;

public class ApplicationLoaderImpl extends ApplicationLoader {
    @Override
    protected String onGetApplicationId() {
        return BuildConfig.APPLICATION_ID;
    }

    @Override
    public void onCreate() {
        Problems.watchCrashes(this);
        super.onCreate();
        LogCleanup.run(this);
        MessageAlerts.turnOff(this);
        Updater.onAppStart(this);
        SilentUpdate.register(this);
    }
}
