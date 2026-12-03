"""NIMS Results ASGI entrypoint.

Keeps the existing HTML downloader unchanged while exposing the private,
read-only API for an authorized ChatGPT connection. Neither browser login nor
patient access is enabled by importing this module.
"""
from app import app
from chatgpt_api import router as private_results_router

app.include_router(private_results_router)
