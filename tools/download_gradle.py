import urllib.request, ssl, os, sys

ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE

url = 'https://services.gradle.org/distributions/gradle-8.9-bin.zip'
dest = os.path.expanduser('~/.gradle/wrapper/dists/gradle-8.9-bin')
os.makedirs(dest, exist_ok=True)
zip_path = os.path.join(dest, 'gradle-8.9-bin.zip')

if not os.path.exists(zip_path):
    print('Downloading gradle-8.9-bin.zip...', flush=True)
    urllib.request.urlretrieve(url, zip_path, context=ctx)
    print(f'Downloaded: {os.path.getsize(zip_path)} bytes', flush=True)
else:
    print(f'Already cached: {os.path.getsize(zip_path)} bytes', flush=True)
