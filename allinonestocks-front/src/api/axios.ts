import axios from 'axios';
import { getToken } from './auth';

// 백엔드 주소 (나중에 배포 시에는 이 부분만 바꾸면 됨)
// Vite Proxy를 쓸 것이므로 상대경로 '/api'로 설정해도 됩니다.
const api = axios.create({
  baseURL: '/api', 
  headers: {
    'Content-Type': 'application/json',
  },
});

// [요청 인터셉터] 모든 API 요청이 나가기 전에 실행됨
api.interceptors.request.use(
  (config) => {
    // 1. 메모리에 있는 현재 세션 토큰을 사용
    const token = getToken();
    
    // 2. 토큰이 있다면 헤더에 'Bearer 토큰' 형태로 추가
    if (token && !config.headers.Authorization) {
      config.headers['Authorization'] = `Bearer ${token}`;
    }
    return config;
  },
  (error) => {
    return Promise.reject(error);
  }
);

export default api;