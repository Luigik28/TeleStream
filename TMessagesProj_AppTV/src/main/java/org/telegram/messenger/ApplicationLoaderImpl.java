package org.telegram.messenger;

import org.telegram.messenger.tv.BuildConfig;
import org.telegram.tv.LogCleanup;

public class ApplicationLoaderImpl extends ApplicationLoader {
    @Override
    protected String onGetApplicationId() {
        return BuildConfig.APPLICATION_ID;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        LogCleanup.run(this);
    }
}
