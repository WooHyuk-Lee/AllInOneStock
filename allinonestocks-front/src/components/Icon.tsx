const shapes = {
  market: (
    <>
      {" "}
      <path d="M3 3v18h18M7 14l4-4 4 3 6-7M17 6h4v4" />{" "}
    </>
  ),
  assets: (
    <>
      {" "}
      <path d="M20 8V6a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h13a2 2 0 0 0 2-2v-2M3 8h15a3 3 0 0 1 3 3v5h-6a3 3 0 0 1 0-6h6M16 13h.01" />{" "}
    </>
  ),
  history: (
    <>
      {" "}
      <path d="M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5M12 7v5l3 2" />{" "}
    </>
  ),
  insights: (
    <>
      {" "}
      <path d="M4 5h16v14H4z" />
      <path d="M8 9h8M8 13h5M15.5 16.5l1.7 1.7 2.8-3.3" />{" "}
    </>
  ),
  marketStatus: (
    <>
      {" "}
      <path d="M4 19h16" />
      <path d="M6 15l3-3 3 2 5-6 1 1" />
      <path d="M7 7h3M12 7h5" />{" "}
    </>
  ),
  news: (
    <>
      {" "}
      <path d="M5 6.5A2.5 2.5 0 0 1 7.5 4H19v14H7.5A2.5 2.5 0 0 0 5 20V6.5Z" />
      <path d="M8 8h8M8 11h8M8 14h5" />{" "}
    </>
  ),
  macro: (
    <>
      {" "}
      <path d="M4 19h16" />
      <rect x="6" y="11" width="2.5" height="5" rx="1" />
      <rect x="10.75" y="8" width="2.5" height="8" rx="1" />
      <rect x="15.5" y="5" width="2.5" height="11" rx="1" />{" "}
    </>
  ),
  risk: (
    <>
      {" "}
      <path d="M12 4l8 14H4L12 4Z" />
      <path d="M12 9v4" />
      <path d="M12 16h.01" />{" "}
    </>
  ),
  demoMode: (
    <>
      {" "}
      <path d="M4 7.5A2.5 2.5 0 0 1 6.5 5H19v10H6.5A2.5 2.5 0 0 0 4 17.5V7.5Z" />
      <path d="M8 9h3M8 12h6" />
      <path d="M14.5 10.5l1.5 1.5 3-3" />{" "}
    </>
  ),
  paperMode: (
    <>
      {" "}
      <rect x="4" y="5" width="16" height="12" rx="2" />
      <path d="M8 9h8M8 13h5" />
      <path d="M18 17v2M15 20h6" />{" "}
    </>
  ),
  search: (
    <>
      {" "}
      <circle cx="10.5" cy="10.5" r="6.5" />
      <path d="m16 16 4 4" />{" "}
    </>
  ),
  chevron: (
    <>
      {" "}
      <path d="m9 18 6-6-6-6" />{" "}
    </>
  ),
} as const;
export type IconName = keyof typeof shapes;
export default function Icon({ name }: { name: IconName }) {
  return (
    <svg
      className="ui-icon"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      {shapes[name]}
    </svg>
  );
}
