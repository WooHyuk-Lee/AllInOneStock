import { useState, useRef, type MouseEvent } from 'react';

export const useDraggable = () => {
  const ref = useRef<HTMLDivElement>(null);
  const [isDragging, setIsDragging] = useState(false);
  const [startX, setStartX] = useState(0);
  const [scrollLeft, setScrollLeft] = useState(0);

  const onMouseDown = (e: MouseEvent) => {
    if (!ref.current) return;
    setIsDragging(true);
    setStartX(e.pageX - ref.current.offsetLeft);
    setScrollLeft(ref.current.scrollLeft);
  };

  const onMouseLeave = () => {
    setIsDragging(false);
  };

  const onMouseUp = () => {
    setIsDragging(false);
  };

  const onMouseMove = (e: MouseEvent) => {
    if (!isDragging || !ref.current) return;
    e.preventDefault(); // 텍스트 선택 방지
    const x = e.pageX - ref.current.offsetLeft;
    const walk = (x - startX); // 스크롤 속도 조절
    ref.current.scrollLeft = scrollLeft - walk;
  };

  return {
    ref,
    events: { onMouseDown, onMouseLeave, onMouseUp, onMouseMove },
    style: { cursor: isDragging ? 'grabbing' : 'grab' } // 커서 모양 변경
  };
};