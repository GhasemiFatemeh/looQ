import base64,json,pathlib,urllib.request
settings=dict(line.split('=',1) for line in (pathlib.Path.home()/'apps/restroom-queue/.env').read_text().splitlines() if '=' in line)
request=urllib.request.Request('http://192.168.16.106:8081/api/v1/auth/login',data=json.dumps({'username':'queueadmin','password':settings['BOOTSTRAP_ADMIN_PASSWORD']}).encode(),headers={'Content-Type':'application/json'},method='POST')
with urllib.request.urlopen(request,timeout=20) as response: pair=json.load(response)
assert pair['expiresIn']==28800,'Unexpected administrator access-token lifetime'
segment=pair['accessToken'].split('.')[1]
claims=json.loads(base64.urlsafe_b64decode(segment+'='*(-len(segment)%4)))
assert claims['exp']-claims['iat']==28800,'JWT expiry is not eight hours'
print('PASS: administrator login expiresIn=28800 and JWT exp-iat=28800 seconds')
