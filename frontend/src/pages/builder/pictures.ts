import type { Picture } from '../../api/builder';

/** The kinds of picture the agent can look at. */
export const PICTURE_TYPES = ['image/png', 'image/jpeg', 'image/gif', 'image/webp'];
/** Most pictures in one message. */
export const PICTURES_AT_A_TIME = 5;
/** Pictures larger than this, in bytes, are made smaller before they are sent. */
const LARGEST = 3_500_000;
/** Longest side, in pixels, a picture is sent at; the agent sees no more detail than about this anyway. */
const LONGEST_SIDE = 2000;

/** A picture ready to send, with a preview to show before it is. */
export interface Attached extends Picture {
  /** A data URL of it, to show it. */
  url: string;
}

function dataUrl(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(blob);
  });
}

/**
 * A file someone chose or pasted, as a picture to send. Big ones are scaled down, so a full-screen screenshot still
 * goes; anything that isn't a picture is refused.
 */
export async function attach(file: File): Promise<Attached> {
  if (!PICTURE_TYPES.includes(file.type)) {
    throw new Error(`${file.name || 'That file'} isn't a picture. Add PNG, JPEG, GIF or WebP pictures, like screenshots.`);
  }
  let url = await dataUrl(file);
  let mediaType = file.type;
  // Its size, where the browser can tell; animated GIFs are left as they are.
  const image =
    file.type !== 'image/gif' && typeof createImageBitmap === 'function' ? await createImageBitmap(file).catch(() => null) : null;
  const tooBig = file.size > LARGEST || (image !== null && Math.max(image.width, image.height) > LONGEST_SIDE);
  if (tooBig) {
    if (!image) throw new Error(`${file.name || 'That picture'} is too big to send.`);
    const scale = Math.min(1, LONGEST_SIDE / Math.max(image.width, image.height));
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(image.width * scale);
    canvas.height = Math.round(image.height * scale);
    const context = canvas.getContext('2d');
    if (!context) throw new Error(`${file.name || 'That picture'} is too big to send.`);
    context.drawImage(image, 0, 0, canvas.width, canvas.height);
    // Screenshots stay sharp as PNG; if that is still too big, JPEG.
    url = canvas.toDataURL('image/png');
    mediaType = 'image/png';
    if (url.length * 0.75 > LARGEST) {
      url = canvas.toDataURL('image/jpeg', 0.9);
      mediaType = 'image/jpeg';
    }
  }
  return { name: file.name || null, mediaType, data: url.slice(url.indexOf(',') + 1), url };
}
