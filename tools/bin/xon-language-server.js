#!/usr/bin/env node
/** The language server, over standard input and output. */
import { serve } from '../src/connection.js';
import { VERSION } from '../src/version.js';

serve(process.stdin, process.stdout, VERSION, (status) => process.exit(status));
