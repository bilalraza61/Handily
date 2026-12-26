import { PermissionsAndroid, Platform, type Permission } from 'react-native';

const ANDROID_10 = 29;
const ANDROID_13 = 33;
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

/**
 * From Android 13 on, the notification of a running transfer only shows if people allow it. Android stops asking after
 * two refusals. Transfers work without it, so nothing depends on the answer.
 */
export async function askToNotify(): Promise<void> {
  if (Platform.OS !== 'android' || Platform.Version < ANDROID_13) return;
  try {
    await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
  } catch (error) {
    console.warn('Could not ask to show notifications', error);
  }
}

/** Whether this app may save files without asking first. */
export async function maySaveFiles(): Promise<boolean> {
  if (Platform.OS !== 'android' || Platform.Version >= ANDROID_10) return true;
  return PermissionsAndroid.check(PermissionsAndroid.PERMISSIONS.WRITE_EXTERNAL_STORAGE);
}

/** Up to Android 9, people decide whether an app may save to Downloads. Later versions always allow it. */
export async function askToSaveFiles(): Promise<boolean> {
  if (Platform.OS !== 'android' || Platform.Version >= ANDROID_10) return true;
  const answer = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.WRITE_EXTERNAL_STORAGE);
  return answer === PermissionsAndroid.RESULTS.GRANTED;
}
