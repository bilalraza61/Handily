import { useEffect, useState, type ReactNode } from 'react';
import { AccessibilityInfo, Animated, Easing, StyleSheet, useAnimatedValue, View } from 'react-native';
import Svg, { Path } from 'react-native-svg';

import { filled, usePalette, type Palette } from '@/theme';

const WAVE_LENGTH = 220;
const WAVE_HEIGHT = 14;
/** How far the wave rises above its dips. The rest of the height keeps the dips clear of the overlap below them. */
const WAVE_RISE = WAVE_HEIGHT - 2;

type Props = {
  /** How full the screen is, from 0 to 1. */
  level: number;
  /** Lets the surface move while files are on their way. */
  isMoving: boolean;
  children: (palette: Palette) => ReactNode;
};

/**
 * A screen that holds files the way a glass holds water.
 *
 * The content is drawn twice, once for the empty part and once, clipped to the level, for the full part. That keeps
 * text readable while the surface passes right through it. A clipped view has a straight edge, so the waves above that
 * edge lie behind the first copy. In front of it, they would hide a strip of the text. Only the first copy reacts to
 * touches and screen readers.
 */
export function Vessel({ level, isMoving, children }: Props) {
  const palette = usePalette();
  const [size, setSize] = useState({ width: 0, height: 0 });
  const reducesMotion = useReducedMotion();
  const animatedLevel = useAnimatedValue(level);

  useEffect(() => {
    const animation = Animated.timing(animatedLevel, {
      toValue: level,
      duration: reducesMotion ? 0 : 450,
      easing: Easing.out(Easing.cubic),
      useNativeDriver: true,
    });
    animation.start();
    return () => animation.stop();
  }, [animatedLevel, level, reducesMotion]);

  // Clipping by moving a window down and its content back up by the same distance runs on the native thread.
  const depth = animatedLevel.interpolate({ inputRange: [0, 1], outputRange: [size.height + WAVE_HEIGHT, 0] });
  const counter = animatedLevel.interpolate({ inputRange: [0, 1], outputRange: [-size.height - WAVE_HEIGHT, 0] });

  return (
    <View
      style={[styles.vessel, { backgroundColor: palette.background }]}
      onLayout={({ nativeEvent }) => setSize(nativeEvent.layout)}>
      {size.height > 0 && (
        <Animated.View pointerEvents="none" style={[styles.surface, { transform: [{ translateY: depth }] }]}>
          <Wave width={size.width} isMoving={isMoving && !reducesMotion} />
        </Animated.View>
      )}
      {children(palette)}
      {size.height > 0 && (
        <Animated.View
          pointerEvents="none"
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
          style={[styles.window, { transform: [{ translateY: depth }] }]}>
          <Animated.View style={[StyleSheet.absoluteFill, { transform: [{ translateY: counter }] }]}>
            {children(filled)}
          </Animated.View>
        </Animated.View>
      )}
    </View>
  );
}

/** The surface of the files. Its flat bottom edge sits on whatever is below. */
export function Wave({ width, isMoving = false }: { width: number; isMoving?: boolean }) {
  const shift = useAnimatedValue(0);

  useEffect(() => {
    if (!isMoving) return;
    const animation = Animated.loop(
      Animated.timing(shift, { toValue: -WAVE_LENGTH, duration: 2600, easing: Easing.linear, useNativeDriver: true }),
    );
    animation.start();
    return () => animation.stop();
  }, [isMoving, shift]);

  const count = Math.ceil(width / WAVE_LENGTH) + 1;
  const quarter = WAVE_LENGTH / 4;
  const wave = `c${quarter} 0 ${quarter} ${-WAVE_RISE} ${2 * quarter} ${-WAVE_RISE}s${quarter} ${WAVE_RISE} ${2 * quarter} ${WAVE_RISE}`;
  return (
    <Animated.View style={{ transform: [{ translateX: shift }] }}>
      <Svg width={count * WAVE_LENGTH} height={WAVE_HEIGHT}>
        <Path d={`M0 ${WAVE_RISE}${wave.repeat(count)}V${WAVE_HEIGHT}H0Z`} fill={filled.background} />
      </Svg>
    </Animated.View>
  );
}

export { WAVE_HEIGHT };

function useReducedMotion(): boolean {
  const [reducesMotion, setReducesMotion] = useState(false);
  useEffect(() => {
    AccessibilityInfo.isReduceMotionEnabled().then(setReducesMotion);
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', setReducesMotion);
    return () => subscription.remove();
  }, []);
  return reducesMotion;
}

const styles = StyleSheet.create({
  vessel: { flex: 1, overflow: 'hidden' },
  window: { ...StyleSheet.absoluteFill, overflow: 'hidden', backgroundColor: filled.background },
  // One pixel of overlap hides the seam between the wave and the area below it.
  surface: { position: 'absolute', top: 1 - WAVE_HEIGHT, left: 0 },
});
