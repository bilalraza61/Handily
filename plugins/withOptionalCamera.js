const { withAndroidManifest } = require('expo/config-plugins');

const FEATURES = ['android.hardware.camera', 'android.hardware.camera.autofocus'];

/**
 * Lets Google Play offer the app to phones without a camera, or with a simple one that cannot focus.
 *
 * Asking for the camera permission makes both a requirement unless the app says otherwise. People can also type the
 * code.
 */
module.exports = (config) =>
  withAndroidManifest(config, (android) => {
    const { manifest } = android.modResults;
    const others = (manifest['uses-feature'] ?? []).filter(({ $ }) => !FEATURES.includes($['android:name']));
    const optional = FEATURES.map((name) => ({ $: { 'android:name': name, 'android:required': 'false' } }));
    manifest['uses-feature'] = [...others, ...optional];
    return android;
  });
