import json, os, pathlib, secrets, subprocess, time, urllib.request, urllib.error
base='http://192.168.16.106:8081/api/v1'
def call(method,path,body=None,token=None):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    req=urllib.request.Request(base+path,data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
    with urllib.request.urlopen(req,timeout=20) as response:
        data=response.read()
        return json.loads(data) if data else None
secrets_file=pathlib.Path.home()/'apps/restroom-queue/.env'
config=dict(line.split('=',1) for line in secrets_file.read_text().splitlines() if '=' in line)
admin=call('POST','/auth/login',{'username':'queueadmin','password':config['BOOTSTRAP_ADMIN_PASSWORD']})['accessToken']
assert call('GET','/admin/users',token=admin)
username='admin_smoke_'+secrets.token_hex(5)
password=secrets.token_hex(16)+'Aa1!'
user=call('POST','/admin/users',{'firstName':'Admin-created','lastName':'Smoke','username':username,'password':password,'role':'USER','enabled':True},admin)
pair=call('POST','/auth/login',{'username':username,'password':password})
token=pair['accessToken']
try:
    call('GET','/admin/users',token=token)
    raise AssertionError('USER accessed administration')
except urllib.error.HTTPError as error:
    assert error.code==403
reservation=None
try:
    call('PATCH','/admin/restrooms/1/status',{'status':'CLEANING'},admin)
    reservation=call('POST','/reservations',{'restroomPreference':'ANY','estimatedDurationMinutes':2},token)
    assert reservation['restroomId']==2
    call('PATCH','/admin/restrooms/1/status',{'status':'AVAILABLE'},admin)
    rid=reservation['id']
    call('POST',f'/reservations/{rid}/start',{},token)
    subprocess.run(['docker','restart','restroom-queue-api'],check=True,stdout=subprocess.DEVNULL)
    ready=False
    for _ in range(60):
        try:
            with urllib.request.urlopen('http://192.168.16.106:8081/actuator/health',timeout=3) as response:
                if json.load(response)['status']=='UP': ready=True;break
        except Exception: pass
        time.sleep(2)
    assert ready,'Application did not recover'
    current=call('GET',f'/reservations/{rid}',token=token)
    assert current['status']=='IN_USE' and current['ticketNumber']==reservation['ticketNumber']
    call('POST',f'/admin/reservations/{rid}/force-complete',{'physicalVacancyConfirmed':True,'reason':'Dedicated smoke reservation; no physical occupant; vacancy verified for deployment test'},admin)
    assert call('GET',f'/reservations/{rid}',token=token)['status']=='COMPLETED'
finally:
    try: call('PATCH','/admin/restrooms/1/status',{'status':'AVAILABLE'},admin)
    except Exception: pass
    if reservation:
        try:
            current=call('GET',f"/reservations/{reservation['id']}",token=token)
            if current['status']=='IN_USE': call('POST',f"/reservations/{reservation['id']}/complete",{},token)
            elif current['status'] in ('WAITING','READY'): call('POST',f"/reservations/{reservation['id']}/cancel",{},token)
        except Exception: print('Cleanup requires inspection')
call('PATCH',f"/admin/users/{user['ID']}",{'enabled':False},admin)
for path,method,body in [('/auth/me','GET',None),('/auth/refresh','POST',{'refreshToken':pair['refreshToken']})]:
    try:
        call(method,path,body,token)
        raise AssertionError('Disabled account accepted')
    except urllib.error.HTTPError as error:
        assert error.code in (401,403)
print('PASS: administrator creation/list, USER authorization, maintenance, restart recovery of IN_USE reservation, audited override, deactivation and token rejection')
