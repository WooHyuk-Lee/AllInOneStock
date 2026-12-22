export function requestSequence() {
  let generation = 0;
  return {
    begin() {
      const ticket = ++generation;
      return () => ticket === generation;
    },
    invalidate() {
      generation++;
    },
  };
}
