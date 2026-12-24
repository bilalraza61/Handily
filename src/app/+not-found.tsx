import { Redirect } from 'expo-router';

/** Links from older or newer versions may lead nowhere. */
export default function NotFound() {
  return <Redirect href="/" />;
}
