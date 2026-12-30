// Hand-drawn 24x24 icons. The script puts them into the page as an inline SVG sprite,
// because Chromium does not load an external <use> file over file://.
const cloud = '<path d="M7 19h10.2a4.3 4.3 0 0 0 .6-8.55A6.1 6.1 0 0 0 6.1 9.7 4.7 4.7 0 0 0 7 19z"/>';

const icons = {
  // Sync states
  synced: cloud + '<path d="M9.2 13.8l2.1 2.1 3.7-3.9"/>',
  waiting: cloud + '<path d="M12 16.4v-5M9.8 13.2L12 11l2.2 2.2"/>',
  conflict: '<path d="M12 21v-7L5 6M12 14l7-8M5 11V5.5h5.5M19 11V5.5h-5.5"/>',
  missing: '<path d="M9.2 5.4a6.1 6.1 0 0 1 8.6 5.05 4.3 4.3 0 0 1 2.7 6.5M17 19H7a4.7 4.7 0 0 1-.9-9.3M4 3.5l16.5 17"/>',

  // Actions and navigation
  search: '<circle cx="10.5" cy="10.5" r="6"/><path d="M15 15l5.5 5.5"/>',
  sync: '<path d="M19.5 10A8 8 0 0 0 5.5 7.3L4 9M4 4.5V9h4.5M4.5 14a8 8 0 0 0 14 2.7L20 15M20 19.5V15h-4.5"/>',
  more: '<path d="M12 5.5v.01M12 12v.01M12 18.5v.01" stroke-width="3.6"/>',
  back: '<path d="M20 12H4.5M11 5l-7 7 7 7"/>',
  add: '<path d="M12 5v14M5 12h14"/>',
  down: '<path d="M12 5v14M6 13l6 6 6-6"/>',
  up: '<path d="M12 19V5M6 11l6-6 6 6"/>',
  open: '<path d="M9 5.5l6.5 6.5L9 18.5"/>',
  restore: '<path d="M4 4.5V10h5.5M4.5 9.5a8.2 8.2 0 1 1-.6 5"/>',

  // Activity log
  done: '<circle cx="12" cy="12" r="9"/><path d="M8 12.3l2.8 2.8L16 9.6"/>',
  uploaded: '<path d="M12 16V4.5M7 9l5-5 5 5M5 20h14"/>',
  downloaded: '<path d="M12 4v11.5M7 11l5 5 5-5M5 20h14"/>',
  offline: '<path d="M12 19v.01M8.5 15.2a5 5 0 0 1 5-1.2M5.5 11.7a10 10 0 0 1 4.3-2.4M14 9.1a10 10 0 0 1 4.5 2.6M2.5 8a14.5 14.5 0 0 1 4.2-2.7M11 4a14.5 14.5 0 0 1 10.5 4M4.5 3.5l15 16"/>',

  // Status bar
  wifi: '<path d="M12 20L2 8.5a15 15 0 0 1 20 0z" fill="currentColor" stroke="none"/>',
  battery: '<path d="M8 5h2V3h4v2h2a1.5 1.5 0 0 1 1.5 1.5v13A1.5 1.5 0 0 1 16 21H8a1.5 1.5 0 0 1-1.5-1.5v-13A1.5 1.5 0 0 1 8 5z" fill="currentColor" stroke="none"/>',
};

document.body.insertAdjacentHTML('beforeend', '<svg width="0" height="0" style="position:absolute" aria-hidden="true">' +
  Object.entries(icons).map(([id, body]) => `<symbol id="${id}" viewBox="0 0 24 24">${body}</symbol>`).join('') + '</svg>');
