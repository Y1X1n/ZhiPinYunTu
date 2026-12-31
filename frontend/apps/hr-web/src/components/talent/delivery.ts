// Only opt-in demo builds offer sample accounts and test data.
export const demoBuild = import.meta.env.VITE_DEMO_LOGIN_FILL === 'true';
