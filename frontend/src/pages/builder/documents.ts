import type { Attachment } from '../../api/builder';

/** The kinds of document the agent can read, as the file chooser offers them. */
export const DOCUMENT_TYPES = [
  '.pdf',
  '.docx',
  '.txt',
  '.md',
  '.markdown',
  '.csv',
  'application/pdf',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'text/plain',
  'text/markdown',
  'text/csv',
];
/** Most documents in one message. */
export const DOCUMENTS_AT_A_TIME = 3;
/** Largest document, in bytes. */
const LARGEST = 10_000_000;

/** A document ready to send, with its size to show before it is. */
export interface Opened extends Attachment {
  size: number;
}

function base64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const url = String(reader.result);
      resolve(url.slice(url.indexOf(',') + 1));
    };
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
}

/** Whether a file is a document the agent can read, from its name. */
export function isDocument(file: File): boolean {
  return /\.(pdf|docx|txt|md|markdown|csv)$/i.test(file.name);
}

/** A file someone chose or dropped, as a document to send; anything the agent can't read is refused, saying why. */
export async function openDocument(file: File): Promise<Opened> {
  const name = file.name || 'That file';
  if (/\.doc$/i.test(file.name)) {
    throw new Error(`${name} is an old Word document. Save it as .docx or PDF and attach that.`);
  }
  if (!isDocument(file)) {
    throw new Error(`${name} isn't a document the agent can read. Attach a PDF, a Word document (.docx) or a text file.`);
  }
  if (file.size === 0) throw new Error(`${name} is empty.`);
  if (file.size > LARGEST) throw new Error(`${name} is too big: documents can be at most 10 MB.`);
  return { name: file.name || null, data: await base64(file), size: file.size };
}

/** A document's size, as people say it. */
export function sizeOf(bytes: number): string {
  if (bytes < 1000) return `${bytes} bytes`;
  if (bytes < 1_000_000) return `${Math.round(bytes / 1000)} KB`;
  return `${(bytes / 1_000_000).toFixed(1)} MB`;
}
