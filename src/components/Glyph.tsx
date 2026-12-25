import Svg, { Path } from 'react-native-svg';

const PATHS = {
  back: 'M15 4.5L7.5 12L15 19.5',
  close: 'M5.5 5.5L18.5 18.5M18.5 5.5L5.5 18.5',
  plus: 'M12 4V20M4 12H20',
  up: 'M12 21V4M4.5 11.5L12 4L19.5 11.5',
  down: 'M12 3V20M4.5 12.5L12 20L19.5 12.5',
};

type Props = { name: keyof typeof PATHS; color: string; size?: number };

/** Icons with the same round, heavy stroke as the logo. */
export function Glyph({ name, color, size = 24 }: Props) {
  return (
    <Svg width={size} height={size} viewBox="0 0 24 24" fill="none">
      <Path d={PATHS[name]} stroke={color} strokeWidth={2.8} strokeLinecap="round" strokeLinejoin="round" />
    </Svg>
  );
}
