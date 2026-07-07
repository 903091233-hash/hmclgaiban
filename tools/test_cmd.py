import socket, json
s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
s.settimeout(5)
try:
    s.connect(('127.0.0.1', 25580))
    print('Agent ONLINE')
    payload = json.dumps({"type":"Command","command":"/msg 3pileo 远程命令测试成功 :)"}) + "\n"
    s.sendall(payload.encode('utf-8'))
    print('Sent:', payload.strip())
except Exception as e:
    print(f'Error: {e}')
finally:
    s.close()
