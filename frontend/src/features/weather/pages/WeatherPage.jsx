import { Navigate } from 'react-router-dom'

/** 이전 날씨 분석 주소는 간단한 실제 날씨를 표시하는 홈으로 연결한다. */
export default function WeatherPage() {
  return <Navigate to="/" replace />
}
