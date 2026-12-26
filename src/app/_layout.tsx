import HandilyTransfer from '@modules/handily-transfer';
import { DarkTheme, DefaultTheme, router, Stack, ThemeProvider, usePathname } from 'expo-router';
import { useEffect, useEffectEvent } from 'react';
import { Alert } from 'react-native';

import { forgetOldFiles } from '@/lib/history';
import { OutboxProvider, useOutbox } from '@/lib/outbox';
import { usePalette } from '@/theme';

/** Keeps the home screen below a screen that was opened with a link, so that Back leads there. */
export const unstable_settings = { anchor: 'index' };

export default function RootLayout() {
  return (
    <OutboxProvider>
      <Screens />
    </OutboxProvider>
  );
}

function Screens() {
  const palette = usePalette();
  const theme = palette.isDark ? DarkTheme : DefaultTheme;
  useSharedFiles();
  return (
    <ThemeProvider value={{ ...theme, colors: { ...theme.colors, background: palette.background } }}>
      <Stack screenOptions={{ headerShown: false }} />
    </ThemeProvider>
  );
}

/** Opens the send screen with the files that someone shared from another app. */
function useSharedFiles() {
  const { replace } = useOutbox();
  const pathname = usePathname();

  const open = useEffectEvent(async () => {
    try {
      const files = await HandilyTransfer.takeSharedFiles();
      void forgetOldFiles(files);
      if (files.length === 0) return;
      replace(files);
    } catch {
      Alert.alert('This can’t be sent', 'Handily only sends files. If this is one, tap Send and pick it there.');
      return;
    }
    // The code on that screen is for other files. If someone is receiving them, going back asks first.
    if (pathname === '/send/offer') router.back();
    else if (pathname === '/browser') router.dismissTo('/send');
    else router.navigate('/send');
  });

  useEffect(() => {
    open();
    const subscription = HandilyTransfer.addListener('onFilesShared', () => open());
    return () => subscription.remove();
  }, []);
}
