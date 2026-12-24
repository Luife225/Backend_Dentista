FROM node:22-alpine
RUN apk add --no-cache git ca-certificates \
    && git config --global url."https://github.com/".insteadOf "ssh://git@github.com/" \
    && git config --global url."https://github.com/".insteadOf "git@github.com:"
WORKDIR /app
COPY package*.json ./
RUN npm install --omit=dev
COPY server.js ./
ENV PORT=8092 \
    NODE_OPTIONS="--max-old-space-size=192"
EXPOSE 8092
CMD ["node", "server.js"]
