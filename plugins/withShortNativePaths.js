const { withGradleProperties } = require('expo/config-plugins');

const KEY = 'expo.android.cmakeObjectPathMax';

/**
 * Makes the native build work on Windows.
 *
 * Expo allows object files with paths of up to 1024 characters. Windows stops at 260 unless someone has turned on long
 * paths, and the build then fails with "ninja: error: mkdir(...): No such file or directory". Setting this to 0 brings
 * back CMake's own limit for each system, so on Windows it shortens long paths by itself.
 */
module.exports = (config) =>
  withGradleProperties(config, (gradle) => {
    gradle.modResults = gradle.modResults.filter((item) => item.type !== 'property' || item.key !== KEY);
    gradle.modResults.push({ type: 'property', key: KEY, value: '0' });
    return gradle;
  });
