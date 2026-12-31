import os
import unittest
from unittest.mock import patch

from v14.identity import image_api_principal


class ImageApiKeyTest(unittest.TestCase):
    key = "a" * 64

    def test_key_only_admits_image_routes(self):
        headers = {"authorization": "Bearer " + self.key}
        with patch.dict(os.environ, {"GATEWAY_IMAGE_API_KEY": self.key}):
            principal = image_api_principal("/gateway/images/models", "GET", headers)
            self.assertIsNotNone(principal)
            self.assertTrue(principal.id.startswith("image-key:"))
            self.assertFalse(principal.engineering_allowed)
            self.assertIsNone(image_api_principal("/gateway/engineering/graph", "POST", headers))
            self.assertIsNone(image_api_principal("/gateway/images/models", "POST", headers))
            self.assertIsNone(image_api_principal("/gateway/images/models", "GET", {"authorization": "Bearer wrong"}))

    def test_disabled_and_browser_requests_are_rejected(self):
        headers = {"authorization": "Bearer " + self.key}
        with patch.dict(os.environ, {"GATEWAY_IMAGE_API_KEY": ""}):
            self.assertIsNone(image_api_principal("/gateway/images/models", "GET", headers))
        with patch.dict(os.environ, {"GATEWAY_IMAGE_API_KEY": self.key}):
            self.assertIsNone(image_api_principal("/gateway/images/models", "GET", dict(headers, origin="https://example.org")))
