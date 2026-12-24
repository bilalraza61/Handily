import HandilyTransfer from '@modules/handily-transfer';
import { Alert } from 'react-native';

import { errorCode } from '@/lib/errors';

/** Opens a received file in another app. */
export async function openFile(uri: string): Promise<void> {
  try {
    await HandilyTransfer.openFile(uri);
  } catch (error) {
    if (errorCode(error) === 'ERR_FILE_GONE') {
      Alert.alert('This file is gone', 'It has been moved or deleted since you received it.');
    } else {
      Alert.alert('No app can open this file', 'You can find it in the Handily folder in your Downloads.');
    }
  }
}
