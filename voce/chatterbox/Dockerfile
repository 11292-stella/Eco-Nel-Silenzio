# Server di Chatterbox (voce clonata) sempre acceso, sulla GPU.
# A differenza di eco-piper, nell'immagine NON ci sono:
#   - il modello (3,2 GB): si scarica al primo avvio in un volume Docker (eco-chatterbox-modello)
#   - i campioni delle voci: sono voci di persone, restano nella cartella campioni/ del PC
#     (montata nel container, che ci puo' anche scrivere le voci registrate dal browser) e mai su Git o dentro un'immagine
#
# Costruire l'immagine (dalla cartella voce\chatterbox):
#   docker build -t eco-chatterbox .
#
# Avviare il container (si riavvia da solo con Docker Desktop, come eco-piper ed eco-rabbitmq):
#   docker run -d --name eco-chatterbox --gpus all -p 127.0.0.1:5051:5051 `
#     -v eco-chatterbox-modello:/cache/huggingface `
#     -v "${PWD}\campioni:/app/campioni" `
#     --restart unless-stopped eco-chatterbox
#
# Le voci sono TUTTI i campioni/<id>.wav: per una voce nuova basta il file e un riavvio (docker restart eco-chatterbox).
# Un'altra voce predefinita (al posto di giuseppe): in fondo al docker run, es. ... eco-chatterbox python server.py stella
# Log:     docker logs -f eco-chatterbox
# Fermare: docker stop eco-chatterbox   (libera i ~3 GB della GPU)

# La stessa versione di Python del .venv di prova-voce
FROM python:3.11-slim

WORKDIR /app

# Prima solo le librerie: questo strato (pesante) si ricostruisce solo se cambia requirements.txt
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# Poi il server
COPY server.py .

# Dentro il container il server deve rispondere su 0.0.0.0, altrimenti da fuori non si raggiunge (vedi server.py)
ENV ECO_HOST=0.0.0.0
# Dove Hugging Face tiene il modello scaricato: e' il volume montato con -v
ENV HF_HOME=/cache/huggingface
# I print del server arrivano subito in "docker logs", senza aspettare
ENV PYTHONUNBUFFERED=1

EXPOSE 5051

# Si caricano tutte le voci di campioni/; giuseppe e' quella predefinita
CMD ["python", "server.py", "giuseppe"]
