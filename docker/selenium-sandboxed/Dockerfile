# Selenium standalone Chrome with Chrome's own sandbox left on.
#
# The stock image's Chrome wrapper always passes --no-sandbox. This removes it.
# Chrome then needs user namespaces from the host and will not start without
# them: check that a session opens in a non-production environment before
# pointing `selenium_image` at this image.
#
# Keep the tag in step with the `selenium_image` Terraform default.
FROM selenium/standalone-chrome:4.27.0

USER root
RUN sed -i 's/ --no-sandbox / /' /opt/google/chrome/google-chrome \
    && ! grep -q -- ' --no-sandbox ' /opt/google/chrome/google-chrome
USER 1200
