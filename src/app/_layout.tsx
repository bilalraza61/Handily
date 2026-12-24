import HandilyTransfer from '@modules/handily-transfer';
import { DarkTheme, DefaultTheme, router, Stack, ThemeProvider } from 'expo-router';
import { useEffect } from 'react';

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
  useEffect(() => {
    const open = async () => {
      const files = await HandilyTransfer.takeSharedFiles();
      if (files.length === 0) return;
      replace(files);
      router.navigate('/send');
    };
    open();
    const subscription = HandilyTransfer.addListener('onFilesShared', open);
    return () => subscription.remove();
  }, [replace]);
}
