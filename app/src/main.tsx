import '@fontsource-variable/archivo/wdth.css';
import { render } from 'preact';
import './style.css';
import { Camera } from './ui/Camera';
import { Home, Setup } from './ui/Home';
import { Room, Settings } from './ui/More';
import { Play } from './ui/Play';
import { Stats } from './ui/Stats';
import { route } from './ui/bits';
import './voice';

function App() {
  const [, page, arg] = route.value.split('/');
  switch (page) {
    case 'new': return <Setup key={arg} id={arg} />;
    case 'play': return <Play />;
    case 'camera': return <Camera />;
    case 'stats': return <Stats />;
    case 'room': return <Room />;
    case 'settings': return <Settings />;
    default: return <Home />;
  }
}
render(<App />, document.getElementById('app')!);
if ('serviceWorker' in navigator && import.meta.env.PROD) addEventListener('load', () => { navigator.serviceWorker.register('./sw.js').catch(() => {}); });
