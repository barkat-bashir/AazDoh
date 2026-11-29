const API_HOST = (import.meta.env.VITE_API_BASE_URL || (import.meta.env.PROD ? 'https://aazdoh.onrender.com' : '')).trim();
const BASE_URL = `${API_HOST.replace(/\/$/, '')}/api/v1`;

export interface ApiResponse<T> {
  success: boolean;
  message: string;
  data: T;
  timestamp: string;
}

export class ApiError extends Error {
  constructor(public message: string, public status?: number, public errors?: Record<string, string>) {
    super(message);
    this.name = 'ApiError';
  }
}

// Global refresh mutex and queue to prevent refresh storms
let isRefreshing = false;
let failedQueue: Array<{
  resolve: (token: string) => void;
  reject: (err: any) => void;
}> = [];

const processQueue = (error: any, token: string | null = null) => {
  failedQueue.forEach((promise) => {
    if (error) {
      promise.reject(error);
    } else {
      promise.resolve(token!);
    }
  });
  failedQueue = [];
};

function clearLocalSessionAndNotify() {
  localStorage.removeItem('aazdoh_token');
  localStorage.removeItem('aazdoh_user');
  window.dispatchEvent(new CustomEvent('auth:session_expired'));
}

export async function request<T>(endpoint: string, options: RequestInit = {}): Promise<T> {
  const token = localStorage.getItem('aazdoh_token');
  
  const headers = new Headers(options.headers || {});
  if (!headers.has('Content-Type') && !(options.body instanceof FormData)) {
    headers.set('Content-Type', 'application/json');
  }
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  const url = `${BASE_URL}${endpoint.startsWith('/') ? endpoint : `/${endpoint}`}`;
  
  try {
    const response = await fetch(url, {
      ...options,
      headers,
      credentials: 'include',
    });

    const isAuthEndpoint = endpoint.includes('/auth/');

    // Handle 401 Unauthorized
    if (response.status === 401) {
      // If the 401 came from login, register, or refresh itself, do not loop
      if (isAuthEndpoint) {
        const errData: ApiResponse<any> = await response.json().catch(() => ({
          success: false,
          message: 'Authentication failed',
          data: null,
          timestamp: new Date().toISOString(),
        }));

        if (endpoint.includes('/refresh')) {
          clearLocalSessionAndNotify();
          throw new ApiError('Session expired. Please log in again.', 401);
        }

        throw new ApiError(errData.message || 'Invalid email or password', 401);
      }

      // If another refresh is already in flight, queue this request
      if (isRefreshing) {
        return new Promise<string>((resolve, reject) => {
          failedQueue.push({ resolve, reject });
        }).then((newToken) => {
          const retryHeaders = new Headers(options.headers || {});
          if (!retryHeaders.has('Content-Type') && !(options.body instanceof FormData)) {
            retryHeaders.set('Content-Type', 'application/json');
          }
          retryHeaders.set('Authorization', `Bearer ${newToken}`);
          return request<T>(endpoint, {
            ...options,
            headers: retryHeaders,
          });
        });
      }

      // First request encountering 401: initiate refresh
      isRefreshing = true;

      try {
        const refreshResponse = await fetch(`${BASE_URL}/auth/refresh`, {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
          },
          credentials: 'include',
        });

        if (!refreshResponse.ok) {
          throw new Error('Refresh token invalid or expired');
        }

        const refreshData: ApiResponse<{ accessToken: string }> = await refreshResponse.json();
        const newAccessToken = refreshData.data?.accessToken;

        if (!newAccessToken) {
          throw new Error('No access token returned from refresh');
        }

        localStorage.setItem('aazdoh_token', newAccessToken);
        isRefreshing = false;
        processQueue(null, newAccessToken);

        // Replay original request with the new access token
        const retryHeaders = new Headers(options.headers || {});
        if (!retryHeaders.has('Content-Type') && !(options.body instanceof FormData)) {
          retryHeaders.set('Content-Type', 'application/json');
        }
        retryHeaders.set('Authorization', `Bearer ${newAccessToken}`);

        return request<T>(endpoint, {
          ...options,
          headers: retryHeaders,
        });
      } catch (refreshErr) {
        isRefreshing = false;
        processQueue(refreshErr, null);
        clearLocalSessionAndNotify();
        throw new ApiError('Session expired. Please log in again.', 401);
      }
    }

    const data: ApiResponse<T> = await response.json().catch(() => ({
      success: response.ok,
      message: response.statusText,
      data: null as any,
      timestamp: new Date().toISOString()
    }));

    if (!response.ok || data.success === false) {
      throw new ApiError(data.message || 'An error occurred', response.status);
    }

    return data.data;
  } catch (error: any) {
    if (error instanceof ApiError) {
      throw error;
    }
    throw new ApiError(error.message || 'Network error occurred. Please check your connection.');
  }
}
