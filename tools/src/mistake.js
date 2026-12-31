/** A mistake, and how far the reader had come when it found it. */
export class Mistake extends Error {
  constructor(message, offset) {
    super(message);
    this.offset = offset;
  }
}
