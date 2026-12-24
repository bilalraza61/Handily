import { PermissionsAndroid, Platform, type Permission } from 'react-native';

const ANDROID_17 = 37;
const LOCAL_NETWORK = 'android.permission.ACCESS_LOCAL_NETWORK' as Permission;

/**
 * From Android 17 on, people can keep apps off the local network. Connections then run into a timeout, with nothing
 * to tell why. Older versions, and apps that target them, get access without asking.
 *
 * The answer is not returned on purpose: if access really is missing, connecting fails and explains what to check.
 */
export async function askForLocalNetwork(): Promise<void> {
  if (Platform.OS !== 'android' || Platform.Version < ANDROID_17) return;
  try {
    await PermissionsAndroid.request(LOCAL_NETWORK);
  } catch (error) {
    console.warn('Could not ask for access to the local network', error);
  }
}
