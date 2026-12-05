import MypageShell from './MypageShell';

export const metadata = { title: '마이페이지' };

export default function MypageLayout({ children }) {
  return <MypageShell>{children}</MypageShell>;
}
