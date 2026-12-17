package org.telegram.tv.update;

import androidx.core.content.FileProvider;

/**
 * Gives Android's installer the downloaded APK (cache/update/, see res/xml/update_paths.xml).
 * A subclass because the library already declares FileProvider, for its own folders, and a
 * manifest can't declare the same class twice.
 */
public class UpdateFileProvider extends FileProvider {
}
