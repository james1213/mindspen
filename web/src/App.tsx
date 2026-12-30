import { useSyncExternalStore } from 'react';
import { session } from './container';
import { isDesktop } from './platform';
import { MoveReport } from './ui/DataFolderDialog';
import { DesktopShell } from './ui/DesktopShell';
import { LoginScreen } from './ui/LoginScreen';
import { MainScreen } from './ui/MainScreen';
import { RegisterScreen } from './ui/RegisterScreen';
import { ResetPasswordScreen } from './ui/ResetPasswordScreen';
import { useLocation } from './ui/router';

export function App() {
  return (
    <>
      <Screen />
      {isDesktop && <DesktopShell />}
      {isDesktop && <MoveReport />}
    </>
  );
}

function Screen() {
  const state = useSyncExternalStore(session.subscribe, session.getSnapshot);
  const url = useLocation();
  const invite = url.pathname === '/register' ? url.searchParams.get('invite') : null;

  if (url.pathname === '/reset') return <ResetPasswordScreen />;
  if (state.status === 'loading') return <div className="splash" aria-busy="true" />;
  if (state.status === 'loggedIn') return <MainScreen url={url} />;
  if (invite) return <RegisterScreen token={invite} />;
  return <LoginScreen expired={state.reason === 'expired'} />;
}
