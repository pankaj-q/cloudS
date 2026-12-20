/** @type {import('tailwindcss').Config} */
module.exports = {
  darkMode: 'class',
  content: [
    './index.html',
    './src/**/*.{js,ts,jsx,tsx}',
  ],
  theme: {
    extend: {
      radius: {
        clay: '1.5rem',
        pill: '999px',
      },
    },
  },
  plugins: [],
}
