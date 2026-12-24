import { usePreventRemove } from 'expo-router';
import { useState } from 'react';
import { Alert } from 'react-native';

/** Asks before leaving the screen would cut off a transfer. */
export function useStopConfirmation(isRunning: boolean, question: { title: string; message: string; stop: string }) {
  const [isConfirmed, setIsConfirmed] = useState(false);
  usePreventRemove(isRunning && !isConfirmed, ({ repeat }) => {
    Alert.alert(question.title, question.message, [
      { text: 'Keep going', style: 'cancel' },
      {
        text: question.stop,
        style: 'destructive',
        onPress: () => {
          setIsConfirmed(true);
          repeat();
        },
      },
    ]);
  });
}
