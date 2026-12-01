"""`python -m learn_backend.worker run-once | loop | grade-loop` (FR-13, FR-24)."""

import logging
import sys

from learn_backend.worker import main

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
sys.exit(main())
