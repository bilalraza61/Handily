const { withAndroidManifest } = require('expo/config-plugins');

/**
 * Keeps the layout as it is on phones that are set to Urdu or Arabic, for example.
 *
 * Android would mirror it there, although all text in this app is English. Remove this once there are translations.
 */
module.exports = (config) =>
  withAndroidManifest(config, (android) => {
    android.modResults.manifest.application[0].$['android:supportsRtl'] = 'false';
    return android;
  });
